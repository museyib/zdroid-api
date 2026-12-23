package az.inci.zdroid.api.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import az.inci.zdroid.api.config.ZdroidProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The store itself must refuse traversal, independent of what the web layer lets through. */
class ItemImageStoreTest {

    @TempDir
    Path root;

    private ItemImageStore store(Path dir) {
        return new ItemImageStore(new ZdroidProperties(null, null, null, new ZdroidProperties.Images(dir.toString()), null, null, null));
    }

    @Test
    void findsPhotosAndListsCodesCaseInsensitively() throws Exception {
        Path img = Files.createDirectory(root.resolve("img"));
        Files.writeString(img.resolve("Inv1.jpg"), "x");
        Files.writeString(img.resolve("notes.txt"), "x");
        ItemImageStore store = store(img);

        assertThat(store.find("Inv1", 0)).isPresent();
        assertThat(store.find("INV2", 0)).isEmpty();
        assertThat(ItemImageStore.hasImage(store.codesWithImage(), "INV1")).isTrue();
        assertThat(store.codesWithImage()).containsExactly("inv1");
    }

    @Test
    void listsAnItemsPhotosByNumberWithGapsAndWithoutAMainOne() throws Exception {
        Path img = Files.createDirectory(root.resolve("img"));
        for (String name : List.of("a1.jpg", "A1_10.JPG", "a1_2.jpg", "a1_1.png", "a1_x.jpg", "a1_0.jpg", "a11.jpg", "a11_1.jpg", "b.1_3.jpg", "bx1.jpg")) {
            Files.writeString(img.resolve(name), name);
        }
        ItemImageStore store = store(img);

        assertThat(store.numbers("A1")).containsExactly(0, 2, 10);
        assertThat(store.numbers("b.1")).as("no main photo; the dot is only a dot").containsExactly(3);
        assertThat(store.numbers("NONE")).isEmpty();
        assertThat(store.numbers("../img/a1")).isEmpty();
        assertThat(store.find("a1", 2)).hasValueSatisfying(p -> assertThat(p.getFileName()).hasToString("a1_2.jpg"));
        assertThat(store.find("a1", 3)).isEmpty();
    }

    @Test
    void refusesCodesThatPointOutsideTheFolder() throws Exception {
        Path img = Files.createDirectory(root.resolve("img"));
        Files.writeString(root.resolve("secret.jpg"), "x");
        ItemImageStore store = store(img);

        assertThat(store.find("../secret", 0)).isEmpty();
        assertThat(store.find("..\\secret", 0)).isEmpty();
        assertThat(store.find("..", 0)).isEmpty();
    }

    @Test
    void noFolderConfiguredMeansNoPhotos() {
        ItemImageStore store = new ItemImageStore(new ZdroidProperties(null, null, null, null, null, null, null));
        assertThat(store.find("INV1", 0)).isEmpty();
        assertThat(store.numbers("INV1")).isEmpty();
        assertThat(store.codesWithImage()).isEmpty();
    }
}
