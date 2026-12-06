package de.waterdu.atlantis.level.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link RuntimeLevelStore}.
 */
class RuntimeLevelStoreTest {

    /**
     * Checks that a missing file gives an empty store and that nothing is written until a change.
     *
     * @param dir a temporary directory
     */
    @Test
    void missingFileGivesAnEmptyStore(@TempDir Path dir) {
        var file = dir.resolve("atlantis").resolve(RuntimeLevelStore.FILE_NAME);

        var store = RuntimeLevelStore.load(file);

        assertThat(store.live()).isEmpty();
        assertThat(store.removed()).isEmpty();
        assertThat(file).doesNotExist();
    }

    /**
     * Checks that live and removed levels are written at once and read back.
     *
     * @param dir a temporary directory
     */
    @Test
    void changesAreWrittenAndReadBack(@TempDir Path dir) {
        var file = dir.resolve(RuntimeLevelStore.FILE_NAME);
        var store = RuntimeLevelStore.load(file);

        store.markLive("test:a", StorageMode.TRANSIENT, dir.resolve("a"));
        store.markLive("test:b", StorageMode.PERSISTENT, dir.resolve("b"));
        store.markRemoved("test:b");

        var loaded = RuntimeLevelStore.load(file);
        assertThat(loaded.live()).containsOnlyKeys("test:a");
        assertThat(loaded.live().get("test:a").storage()).isEqualTo(StorageMode.TRANSIENT);
        assertThat(loaded.live().get("test:a").directory()).isEqualTo(dir.resolve("a").toString());
        assertThat(loaded.isRemoved("test:b")).isTrue();
        assertThat(loaded.isRemoved("test:a")).isFalse();
        assertThat(dir.resolve(RuntimeLevelStore.FILE_NAME + ".tmp")).doesNotExist();
    }

    /**
     * Checks that a level that is created again is no longer a removed level.
     *
     * @param dir a temporary directory
     */
    @Test
    void aCreatedLevelForgetsTheRemoval(@TempDir Path dir) {
        var store = RuntimeLevelStore.load(dir.resolve(RuntimeLevelStore.FILE_NAME));
        store.markLive("test:a", StorageMode.TRANSIENT, dir);
        store.markRemoved("test:a");
        store.markLive("test:a", StorageMode.TRANSIENT, dir);

        store.markCreated("test:a");

        assertThat(store.isRemoved("test:a")).isFalse();
        assertThat(store.live()).containsOnlyKeys("test:a");
    }

    /**
     * Checks that a creation that fails after its key is recorded as live keeps the earlier removal of the key.
     *
     * @param dir a temporary directory
     */
    @Test
    void aFailedCreationKeepsTheRemoval(@TempDir Path dir) {
        var store = RuntimeLevelStore.load(dir.resolve(RuntimeLevelStore.FILE_NAME));
        store.markLive("test:a", StorageMode.TRANSIENT, dir);
        store.markRemoved("test:a");

        store.markLive("test:a", StorageMode.TRANSIENT, dir);
        store.forget("test:a");

        assertThat(store.isRemoved("test:a")).isTrue();
    }

    /**
     * Checks that levels still recorded as live at startup become removed levels, and that only the levels that are
     * not persistent are counted.
     *
     * @param dir a temporary directory
     */
    @Test
    void leftoversBecomeRemoved(@TempDir Path dir) {
        var file = dir.resolve(RuntimeLevelStore.FILE_NAME);
        var store = RuntimeLevelStore.load(file);
        store.markLive("test:a", StorageMode.TRANSIENT, dir);
        store.markLive("test:b", StorageMode.PERSISTENT, dir);

        var loaded = RuntimeLevelStore.load(file);
        assertThat(loaded.markLeftoversRemoved()).isEqualTo(1);

        assertThat(loaded.live()).isEmpty();
        assertThat(loaded.isRemoved("test:a")).isTrue();
        assertThat(loaded.isRemoved("test:b")).isTrue();
        assertThat(RuntimeLevelStore.load(file).live()).isEmpty();
    }

    /**
     * Checks that forgetting a level removes it from the live levels without marking it removed.
     *
     * @param dir a temporary directory
     */
    @Test
    void forgetDoesNotMarkRemoved(@TempDir Path dir) {
        var store = RuntimeLevelStore.load(dir.resolve(RuntimeLevelStore.FILE_NAME));
        store.markLive("test:a", StorageMode.TRANSIENT, dir);

        store.forget("test:a");

        assertThat(store.live()).isEmpty();
        assertThat(store.isRemoved("test:a")).isFalse();
    }

    /**
     * Checks that only removed levels older than the retention are forgotten.
     *
     * @param dir a temporary directory
     * @throws IOException if the file cannot be written
     */
    @Test
    void pruneForgetsOnlyOldRemovals(@TempDir Path dir) throws IOException {
        var file = dir.resolve(RuntimeLevelStore.FILE_NAME);
        var old = System.currentTimeMillis() - Duration.ofDays(100).toMillis();
        Files.writeString(file, "{\"live\":{},\"removed\":{\"test:old\":" + old + ",\"test:new\":" + System.currentTimeMillis() + "}}");
        var store = RuntimeLevelStore.load(file);

        assertThat(store.pruneRemoved(Duration.ofDays(90))).isEqualTo(1);

        assertThat(store.removed()).containsOnlyKeys("test:new");
    }

    /**
     * Checks that a file that cannot be read is renamed, not deleted, and the store starts empty.
     *
     * @param dir a temporary directory
     * @throws IOException if the directory cannot be listed
     */
    @Test
    void brokenFileIsRenamed(@TempDir Path dir) throws IOException {
        var file = dir.resolve(RuntimeLevelStore.FILE_NAME);
        Files.writeString(file, "{ broken");

        var store = RuntimeLevelStore.load(file);

        assertThat(store.live()).isEmpty();
        assertThat(file).doesNotExist();

        try (var files = Files.list(dir)) {
            assertThat(files.map(path -> path.getFileName().toString())).anyMatch(name -> name.startsWith(RuntimeLevelStore.FILE_NAME + ".broken-"));
        }
    }
}
