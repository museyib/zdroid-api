package az.inci.zdroid.api.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import az.inci.zdroid.api.config.ZdroidProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The store itself must refuse traversal, independent of what the web layer lets through. */
class ItemImageStoreTest {

    @TempDir
    Path root;

    private ItemImageStore store(Path dir) {
        return new ItemImageStore(new ZdroidProperties(null, null, null, new ZdroidProperties.Images(dir.toString()), null, null));
    }

    @Test
    void findsPhotosAndListsCodesCaseInsensitively() throws Exception {
        Path img = Files.createDirectory(root.resolve("img"));
        Files.writeString(img.resolve("Inv1.jpg"), "x");
        Files.writeString(img.resolve("notes.txt"), "x");
        ItemImageStore store = store(img);

        assertThat(store.find("Inv1")).isPresent();
        assertThat(store.find("INV2")).isEmpty();
        assertThat(ItemImageStore.hasImage(store.codesWithImage(), "INV1")).isTrue();
        assertThat(store.codesWithImage()).containsExactly("inv1");
    }

    @Test
    void refusesCodesThatPointOutsideTheFolder() throws Exception {
        Path img = Files.createDirectory(root.resolve("img"));
        Files.writeString(root.resolve("secret.jpg"), "x");
        ItemImageStore store = store(img);

        assertThat(store.find("../secret")).isEmpty();
        assertThat(store.find("..\\secret")).isEmpty();
        assertThat(store.find("..")).isEmpty();
    }

    @Test
    void noFolderConfiguredMeansNoPhotos() {
        ItemImageStore store = new ItemImageStore(new ZdroidProperties(null, null, null, null, null, null));
        assertThat(store.find("INV1")).isEmpty();
        assertThat(store.codesWithImage()).isEmpty();
    }
}
