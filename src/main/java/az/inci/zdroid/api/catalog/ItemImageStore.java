package az.inci.zdroid.api.catalog;

import az.inci.zdroid.api.config.ZdroidProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Item photos stored as {@code <itemCode>.jpg} in one folder, as the legacy service kept them in
 * IIS {@code ~/img}. Without a configured folder every item simply has no photo.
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

    /** The photo file for an item, if any. Codes are validated so a request can never leave the folder. */
    public Optional<Path> find(String itemCode) {
        if (directory == null || itemCode == null || !SAFE_CODE.matcher(itemCode).matches()) {
            return Optional.empty();
        }
        Path file = directory.resolve(itemCode + EXTENSION).normalize();
        return file.startsWith(directory) && Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }
}
