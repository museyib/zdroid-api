package az.inci.zdroid.api.catalog;

import az.inci.zdroid.api.config.ZdroidProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Item photos stored as {@code <itemCode>.jpg} in one folder, as the legacy service kept them in
 * IIS {@code ~/img}; an item's further photos are {@code <itemCode>_1.jpg}, {@code <itemCode>_2.jpg} and so on. Without a configured folder every item simply has no photo.
 */
@Component
public class ItemImageStore {

    private static final Logger log = LoggerFactory.getLogger(ItemImageStore.class);
    private static final Pattern SAFE_CODE = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final String EXTENSION = ".jpg";

    private final Path directory;

    public ItemImageStore(ZdroidProperties props) {
        String dir = props.images().directory();
        this.directory = dir == null || dir.isBlank() ? null : Path.of(dir).toAbsolutePath().normalize();
    }

    /**
     * Codes that have a photo, from one directory listing (a per-item exists() check would be
     * thousands of file-system calls, possibly over a network share). Compared case-insensitively.
     */
    public Set<String> codesWithImage() {
        if (directory == null) {
            return Set.of();
        }
        try (Stream<Path> files = Files.list(directory)) {
            return files.map(p -> p.getFileName().toString().toLowerCase(Locale.ROOT))
                    .filter(name -> name.endsWith(EXTENSION))
                    .map(name -> name.substring(0, name.length() - EXTENSION.length()))
                    .collect(Collectors.toUnmodifiableSet());
        } catch (IOException e) {
            log.warn("Cannot list image directory {}", directory, e);
            return Set.of();
        }
    }

    public static boolean hasImage(Set<String> codesWithImage, String itemCode) {
        return itemCode != null && codesWithImage.contains(itemCode.toLowerCase(Locale.ROOT));
    }

    /**
     * The numbers of an item's photos in order, 0 being the main one ({@code <itemCode>.jpg}). Read from the folder
     * because the numbers can have gaps and the main photo can be missing.
     */
    public List<Integer> numbers(String itemCode) {
        if (directory == null || itemCode == null || !SAFE_CODE.matcher(itemCode).matches()) {
            return List.of();
        }
        Pattern name = Pattern.compile(Pattern.quote(itemCode) + "(?:_([1-9][0-9]{0,3}))?" + Pattern.quote(EXTENSION),
                Pattern.CASE_INSENSITIVE);
        try (Stream<Path> files = Files.list(directory)) {
            return files.map(p -> name.matcher(p.getFileName().toString()))
                    .filter(Matcher::matches)
                    .map(m -> m.group(1) == null ? 0 : Integer.parseInt(m.group(1)))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            log.warn("Cannot list image directory {}", directory, e);
            return List.of();
        }
    }

    /**
     * An item's photo file by its number (see {@link #numbers}), if there is one. Codes are validated so a request
     * can never leave the folder.
     */
    public Optional<Path> find(String itemCode, int number) {
        if (directory == null || itemCode == null || !SAFE_CODE.matcher(itemCode).matches()) {
            return Optional.empty();
        }
        Path file = directory.resolve(itemCode + (number > 0 ? "_" + number : "") + EXTENSION).normalize();
        return file.startsWith(directory) && Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }
}
