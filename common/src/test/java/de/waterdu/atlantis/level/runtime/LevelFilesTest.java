package de.waterdu.atlantis.level.runtime;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the rules of {@link LevelFiles} for the files of a level on real folders, most of all that the levels whose
 * folder is inside the folder of another level keep their files.
 */
class LevelFilesTest {

    private static final List<String> LEVEL = List.of("region/r.0.0.mca", "region/r.-1.12.mca", "region/c.4.-7.mcc", "entities/r.0.0.mca", "poi/r.0.0.mca", "data/raids.dat", "data/mymod/state.dat", "uid.dat", "atlantis_level.json");
    private static final String TRASHED = "-20261221-101112-0a1b2c3d";

    /**
     * Writes the files of a level. The content of each file is its path with the name of the level folder.
     *
     * @param level the folder of the level
     * @throws IOException if a file cannot be written
     */
    private static void write(Path level) throws IOException {
        for (var file : LEVEL) {
            write(level, file);
        }
    }

    /**
     * Writes one file, whose content is its path with the name of the folder.
     *
     * @param folder the folder
     * @param file the path of the file in the folder
     * @throws IOException if the file cannot be written
     */
    private static void write(Path folder, String file) throws IOException {
        var path = folder.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, folder.getFileName() + "/" + file);
    }

    /**
     * Checks that a folder has every file of the level that {@link #write(Path)} wrote.
     *
     * @param level the folder to check
     * @param name the name of the level folder when the files were written
     * @throws IOException if a file cannot be read
     */
    private static void assertWhole(Path level, String name) throws IOException {
        for (var file : LEVEL) {
            assertThat(level.resolve(file)).exists();
            assertThat(Files.readString(level.resolve(file))).isEqualTo(name + "/" + file);
        }
    }

    /**
     * Opens a new zip file as a file system, which stands for another disk: a file cannot be renamed into it.
     *
     * @param file the zip file
     * @return the file system
     * @throws IOException if the file cannot be written
     */
    private static FileSystem otherDisk(Path file) throws IOException {
        return FileSystems.newFileSystem(URI.create("jar:" + file.toUri()), Map.of("create", "true"));
    }

    /**
     * Checks that the trash gets every file of a level, and that its folder is gone.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void trashTakesTheWholeLevel(@TempDir Path dir) throws IOException {
        var level = dir.resolve("dimensions/test/a");
        write(level);

        LevelFiles.trash(level, dir.resolve("trash/test/a" + TRASHED));

        assertWhole(dir.resolve("trash/test/a" + TRASHED), "a");
        assertThat(level).doesNotExist();
    }

    /**
     * Checks that the trash of a parent level keeps each file of a level below its key, also for a key whose second
     * part is a name that the folder of a level uses itself.
     *
     * @param child the path of the child level in the folder of the parent
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @ParameterizedTest
    @ValueSource(strings = {"b", "b/c", "region", "entities", "poi", "data", "data/b", "region/b"})
    void trashOfTheParentKeepsTheChild(String child, @TempDir Path dir) throws IOException {
        var parent = dir.resolve("dimensions/test/a");
        write(parent);
        write(parent.resolve(child));

        LevelFiles.trash(parent, dir.resolve("trash/test/a" + TRASHED));

        assertWhole(dir.resolve("trash/test/a" + TRASHED), "a");
        assertWhole(parent.resolve(child), Path.of(child).getFileName().toString());
        assertThat(parent.resolve("region/r.0.0.mca")).doesNotExist();
        assertThat(parent.resolve("data/raids.dat")).doesNotExist();
        assertThat(dir.resolve("trash/test/a" + TRASHED).resolve(child).resolve("region")).doesNotExist();
    }

    /**
     * Checks that the trash of a child level takes only the child.
     *
     * @param child the path of the child level in the folder of the parent
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @ParameterizedTest
    @ValueSource(strings = {"b", "b/c", "region", "entities", "poi", "data", "data/b"})
    void trashOfTheChildKeepsTheParent(String child, @TempDir Path dir) throws IOException {
        var parent = dir.resolve("dimensions/test/a");
        write(parent.resolve(child));
        write(parent);

        LevelFiles.trash(parent.resolve(child), dir.resolve("trash/test/child" + TRASHED));

        assertWhole(parent, "a");
        assertWhole(dir.resolve("trash/test/child" + TRASHED), Path.of(child).getFileName().toString());
        assertThat(parent.resolve(child).resolve("region")).doesNotExist();
    }

    /**
     * Checks that a child level that has no chunks yet, only the {@code data} folder that the game makes when it loads
     * a level, stays too.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void trashKeepsANewChild(@TempDir Path dir) throws IOException {
        var parent = dir.resolve("dimensions/test/a");
        write(parent);
        Files.createDirectories(parent.resolve("b/data"));
        Files.createDirectories(parent.resolve("data/c/data"));

        LevelFiles.trash(parent, dir.resolve("trash/test/a" + TRASHED));

        assertThat(parent.resolve("b/data")).isDirectory();
        assertThat(parent.resolve("data/c/data")).isDirectory();
    }

    /**
     * Checks that files that Atlantis does not know stay in place.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void trashKeepsUnknownFiles(@TempDir Path dir) throws IOException {
        var level = dir.resolve("dimensions/test/a");
        write(level);
        write(level, "notes.txt");
        write(level, "region/backup.zip");
        write(level, "backup/readme.txt");

        LevelFiles.trash(level, dir.resolve("trash/test/a" + TRASHED));

        assertThat(level.resolve("notes.txt")).exists();
        assertThat(level.resolve("region/backup.zip")).exists();
        assertThat(level.resolve("backup/readme.txt")).exists();
        assertThat(level.resolve("region/r.0.0.mca")).doesNotExist();
    }

    /**
     * Checks that a move that fails after some files puts those files back, so that the level stays whole and no file
     * is lost.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void aMoveThatFailsHalfWayIsUndone(@TempDir Path dir) throws IOException {
        var level = dir.resolve("dimensions/test/a");
        var target = dir.resolve("trash/test/a" + TRASHED);
        write(level);
        write(target, "data/raids.dat");

        assertThatThrownBy(() -> LevelFiles.trash(level, target)).isInstanceOf(IOException.class);

        assertWhole(level, "a");
        assertThat(Files.readString(target.resolve("data/raids.dat"))).isEqualTo(target.getFileName() + "/data/raids.dat");
        assertThat(target.resolve("region/r.0.0.mca")).doesNotExist();
    }

    /**
     * Checks that the rest of a move that stopped half way, for example at a crash, can be moved later, and that both
     * folders together hold each file once.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void aMoveThatStoppedCanGoOn(@TempDir Path dir) throws IOException {
        var level = dir.resolve("dimensions/test/a");
        var target = dir.resolve("trash/test/a" + TRASHED);
        write(level);
        Files.createDirectories(target.resolve("region"));
        Files.move(level.resolve("region/r.0.0.mca"), target.resolve("region/r.0.0.mca"));

        LevelFiles.trash(level, target);

        assertWhole(target, "a");
        assertThat(level).doesNotExist();
    }

    /**
     * Checks that the trash works when it is on another disk.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void trashWorksOnAnotherDisk(@TempDir Path dir) throws IOException {
        var level = dir.resolve("dimensions/test/a");
        write(level);
        write(level.resolve("b"));

        try (var disk = otherDisk(dir.resolve("disk.zip"))) {
            var target = disk.getPath("/trash/test/a" + TRASHED);
            LevelFiles.trash(level, target);

            assertWhole(target, "a");
        }

        assertWhole(level.resolve("b"), "b");
        assertThat(level.resolve("region")).doesNotExist();
    }

    /**
     * Checks that deleting the files of a level, as after a failed creation, keeps the levels in its folder.
     *
     * @param child the path of the child level in the folder of the parent
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @ParameterizedTest
    @ValueSource(strings = {"b", "region", "data", "data/b"})
    void deleteKeepsTheChild(String child, @TempDir Path dir) throws IOException {
        var parent = dir.resolve("a");
        write(parent);
        write(parent.resolve(child));

        LevelFiles.delete(parent);

        assertWhole(parent.resolve(child), Path.of(child).getFileName().toString());
        assertThat(parent.resolve("region/r.0.0.mca")).doesNotExist();
        assertThat(parent.resolve("data/raids.dat")).doesNotExist();
        assertThat(parent.resolve("data/mymod")).doesNotExist();
    }

    /**
     * Checks that deleting the files of a level without other levels in its folder deletes the folder.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void deleteRemovesTheFolder(@TempDir Path dir) throws IOException {
        write(dir.resolve("a"));

        LevelFiles.delete(dir.resolve("a"));

        assertThat(dir.resolve("a")).doesNotExist();
    }

    /**
     * Checks that a folder that is also a folder of the level above the key stays when it becomes empty, because that
     * level makes it only when it loads, and that a copy can be placed in it.
     *
     * @param name the last part of the key of the level
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @ParameterizedTest
    @ValueSource(strings = {"data", "region", "entities", "poi"})
    void aFolderOfTheParentStaysWhenItIsEmpty(String name, @TempDir Path dir) throws IOException {
        var level = dir.resolve("dimensions/test/a").resolve(name);
        write(level);

        LevelFiles.trash(level, dir.resolve("trash/test/child" + TRASHED));

        assertThat(level).isEmptyDirectory();

        write(level);
        LevelFiles.delete(level);

        assertThat(level).isEmptyDirectory();

        assertThat(LevelFiles.isUnused(level.getParent())).isTrue();

        write(dir.resolve("staging/copy"));
        LevelFiles.place(dir.resolve("staging/copy"), level);

        assertWhole(level, "copy");
    }

    /**
     * Checks that a symbolic link to the chunks on another disk is deleted without the files behind it, and that a
     * level folder that is a link stays.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void deleteDoesNotFollowLinks(@TempDir Path dir) throws IOException {
        write(dir.resolve("disk"), "r.0.0.mca");
        Files.createDirectories(dir.resolve("a"));
        Files.createSymbolicLink(dir.resolve("a/region"), dir.resolve("disk"));
        write(dir.resolve("real"));
        write(dir.resolve("real/b"));
        Files.createSymbolicLink(dir.resolve("link"), dir.resolve("real"));

        LevelFiles.delete(dir.resolve("a"));
        LevelFiles.delete(dir.resolve("link"));

        assertThat(dir.resolve("a")).doesNotExist();
        assertThat(dir.resolve("disk/r.0.0.mca")).exists();
        assertWhole(dir.resolve("link/b"), "b");
    }

    /**
     * Checks that a folder that holds only other levels and empty folders is free for a new level, and that a folder
     * with a file of a level or an unknown file is not.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void aFolderWithOnlyOtherLevelsIsUnused(@TempDir Path dir) throws IOException {
        write(dir.resolve("child/b"));
        write(dir.resolve("reserved/region"));
        Files.createDirectories(dir.resolve("empty"));
        write(dir.resolve("level"));
        Files.createDirectories(dir.resolve("loaded/data"));
        write(dir.resolve("unknown"), "notes.txt");
        write(dir.resolve("both"));
        write(dir.resolve("both/b"));

        assertThat(LevelFiles.isUnused(dir.resolve("missing"))).isTrue();
        assertThat(LevelFiles.isUnused(dir.resolve("empty"))).isTrue();
        assertThat(LevelFiles.isUnused(dir.resolve("child"))).isTrue();
        assertThat(LevelFiles.isUnused(dir.resolve("reserved"))).isTrue();
        assertThat(LevelFiles.isUnused(dir.resolve("level"))).isFalse();
        assertThat(LevelFiles.isUnused(dir.resolve("loaded"))).isTrue();
        assertThat(LevelFiles.isUnused(dir.resolve("unknown"))).isFalse();
        assertThat(LevelFiles.isUnused(dir.resolve("both"))).isFalse();
    }

    /**
     * Checks that a copy is placed in a new folder, in an empty folder, and next to the levels that are in the folder.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void placeKeepsTheLevelsInTheFolder(@TempDir Path dir) throws IOException {
        write(dir.resolve("one/a"));
        write(dir.resolve("two/a"));
        write(dir.resolve("three/a"));
        Files.createDirectories(dir.resolve("dimensions/empty"));
        write(dir.resolve("dimensions/parent/b"));
        write(dir.resolve("dimensions/parent/region"));

        LevelFiles.place(dir.resolve("one/a"), dir.resolve("dimensions/new"));
        LevelFiles.place(dir.resolve("two/a"), dir.resolve("dimensions/empty"));
        LevelFiles.place(dir.resolve("three/a"), dir.resolve("dimensions/parent"));

        assertWhole(dir.resolve("dimensions/new"), "a");
        assertWhole(dir.resolve("dimensions/empty"), "a");
        assertWhole(dir.resolve("dimensions/parent"), "a");
        assertWhole(dir.resolve("dimensions/parent/b"), "b");
        assertWhole(dir.resolve("dimensions/parent/region"), "region");
        assertThat(dir.resolve("three/a")).doesNotExist();
    }

    /**
     * Checks that a folder without files in the target does not stop a copy with a folder of the same name, and that the
     * empty folders of another level in the target do.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void placeReplacesAFolderWithoutFiles(@TempDir Path dir) throws IOException {
        write(dir.resolve("staging/a"));
        write(dir.resolve("staging/a/data/maps"), "map.dat");
        var target = dir.resolve("dimensions/a");
        Files.createDirectories(target.resolve("data/maps/empty"));
        assertThat(LevelFiles.isUnused(target)).isTrue();

        LevelFiles.place(dir.resolve("staging/a"), target);

        assertWhole(target, "a");
        assertThat(target.resolve("data/maps/map.dat")).exists();
        assertThat(target.resolve("data/maps/empty")).doesNotExist();

        write(dir.resolve("staging/b"));
        write(dir.resolve("staging/b/data/maps"), "map.dat");
        var other = dir.resolve("dimensions/b/data/maps/data");
        Files.createDirectories(other);

        assertThatThrownBy(() -> LevelFiles.place(dir.resolve("staging/b"), dir.resolve("dimensions/b"))).isInstanceOf(FileAlreadyExistsException.class);
        assertThat(other).isDirectory();
    }

    /**
     * Checks that a copy can be placed on another disk.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void placeWorksOnAnotherDisk(@TempDir Path dir) throws IOException {
        write(dir.resolve("staging/a"));

        try (var disk = otherDisk(dir.resolve("disk.zip"))) {
            var target = disk.getPath("/dimensions/test/a");
            LevelFiles.place(dir.resolve("staging/a"), target);

            assertWhole(target, "a");
        }

        assertThat(dir.resolve("staging/a")).doesNotExist();
    }

    /**
     * Checks that the purge deletes the folders that Atlantis moved to the trash, with the unknown files in them, and
     * keeps a level that an older version moved to the trash with its parent, and folders that Atlantis did not make.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void purgeKeepsOtherLevels(@TempDir Path dir) throws IOException {
        var trash = dir.resolve("trash");
        write(trash.resolve("test/a" + TRASHED));
        write(trash.resolve("test/a" + TRASHED), "notes.txt");
        write(trash.resolve("test/nested/a" + TRASHED));
        write(trash.resolve("test/old-20261121-101112"));
        write(trash.resolve("test/data/a" + TRASHED));
        write(trash.resolve("test/b/region/a" + TRASHED));
        write(trash.resolve("test/parent" + TRASHED));
        write(trash.resolve("test/parent" + TRASHED + "/b"));
        write(trash.resolve("test/mine"));

        var purged = LevelFiles.purge(trash, () -> true);

        assertThat(purged.deleted()).isEqualTo(5);
        assertThat(purged.kept()).containsExactlyInAnyOrder(trash.resolve("test/mine"), trash.resolve("test/parent" + TRASHED + "/b"));

        assertThat(trash.resolve("test/a" + TRASHED)).doesNotExist();
        assertThat(trash.resolve("test/nested")).doesNotExist();
        assertThat(trash.resolve("test/data")).doesNotExist();
        assertThat(trash.resolve("test/b")).doesNotExist();
        assertThat(trash.resolve("test/old-20261121-101112")).doesNotExist();
        assertWhole(trash.resolve("test/parent" + TRASHED + "/b"), "b");
        assertThat(trash.resolve("test/parent" + TRASHED + "/region")).doesNotExist();
        assertWhole(trash.resolve("test/mine"), "mine");
    }

    /**
     * Checks that the purge deletes the trash folder when nothing is left in it, and does nothing without one.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void purgeDeletesTheEmptyTrash(@TempDir Path dir) throws IOException {
        write(dir.resolve("trash/test/a" + TRASHED));

        assertThat(LevelFiles.purge(dir.resolve("trash"), () -> true)).isEqualTo(new LevelFiles.Purged(1, List.of()));
        assertThat(LevelFiles.purge(dir.resolve("trash"), () -> true)).isEqualTo(new LevelFiles.Purged(0, List.of()));

        assertThat(dir.resolve("trash")).doesNotExist();
    }

    /**
     * Checks that the cleanup of the old staging folders deletes only folders with the exact name of a staging folder,
     * and never a namespace, a known level, or a level in a staging folder.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void onlyOldStagingFoldersAreDeleted(@TempDir Path dir) throws IOException {
        var suffix = ".staging-" + UUID.randomUUID();
        write(dir.resolve("test/arena" + suffix));
        write(dir.resolve("test/deep/arena" + suffix));
        write(dir.resolve("test/arena.staging-1"));
        write(dir.resolve("test/arena" + suffix + "-2"));
        write(dir.resolve("test/known" + suffix));
        write(dir.resolve("test/parent" + suffix + "/child"));
        write(dir.resolve("space" + suffix + "/arena"));

        LevelFiles.deleteOldStaging(dir, location -> location.toString().equals("test:known" + suffix));

        assertThat(dir.resolve("test/arena" + suffix)).doesNotExist();
        assertThat(dir.resolve("test/deep/arena" + suffix)).doesNotExist();
        assertWhole(dir.resolve("test/arena.staging-1"), "arena.staging-1");
        assertWhole(dir.resolve("test/arena" + suffix + "-2"), "arena" + suffix + "-2");
        assertWhole(dir.resolve("test/known" + suffix), "known" + suffix);
        assertWhole(dir.resolve("test/parent" + suffix + "/child"), "child");
        assertWhole(dir.resolve("space" + suffix + "/arena"), "arena");
    }

    /**
     * Checks that a move to the trash waits for a purge, and that a purge that is told to stop ends before the next
     * folder, so that the moved level stays whole.
     *
     * @param dir a temporary directory
     * @throws Exception if the test fails
     */
    @Test
    @Timeout(60)
    void aMoveWaitsForAPurgeThatStops(@TempDir Path dir) throws Exception {
        var trash = dir.resolve("trash");
        var level = dir.resolve("dimensions/test/b");
        write(trash.resolve("test/a" + TRASHED));
        write(level);
        var purging = new CountDownLatch(1);
        var stop = new CountDownLatch(1);
        var purge = CompletableFuture.supplyAsync(() -> LevelFiles.purge(trash, () -> {
            purging.countDown();
            try {
                stop.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return false;
        }));
        purging.await();
        var move = new Thread(() -> {
            try {
                LevelFiles.trash(level, trash.resolve("test/b" + TRASHED));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        move.start();
        while (move.getState() != Thread.State.WAITING && move.isAlive()) {
            Thread.onSpinWait();
        }

        var waited = move.isAlive();
        stop.countDown();
        move.join();

        assertThat(waited).isTrue();
        assertThat(purge.join().deleted()).isZero();
        assertWhole(trash.resolve("test/a" + TRASHED), "a" + TRASHED);
        assertWhole(trash.resolve("test/b" + TRASHED), "b");
    }

    /**
     * Checks that a move to the trash and the check of a new folder name the files that stay or are in the way, and
     * that a long list is cut.
     *
     * @param dir a temporary directory
     * @throws IOException if the test fails
     */
    @Test
    void theFilesThatStayAreNamed(@TempDir Path dir) throws IOException {
        var level = dir.resolve("dimensions/test/a");
        write(level);
        write(level.resolve("b"));
        write(level, "notes.txt");
        write(level, "region/backup.zip");

        assertThat(LevelFiles.trash(level, dir.resolve("trash/test/a" + TRASHED))).containsExactly("b", "notes.txt", "region/backup.zip");
        assertThat(LevelFiles.blockers(level)).containsExactly("notes.txt", "region/backup.zip");
        assertThat(LevelFiles.describe(List.of("a", "b"))).isEqualTo("a, b");
        assertThat(LevelFiles.describe(List.of(1, 2, 3, 4, 5, 6, 7))).isEqualTo("1, 2, 3, 4, 5 and 2 more");
    }

    /**
     * Checks the replies of the commands that delete files: they name what stays, and say where to look.
     */
    @Test
    void theRepliesTellWhatStays() {
        var location = ResourceLocation.fromNamespaceAndPath("test", "a");
        var trash = Path.of("world/./atlantis/trash");

        assertThat(RuntimeLevelCommand.trashedReply(location, List.of())).doesNotContain("stay in its folder");
        assertThat(RuntimeLevelCommand.trashedReply(location, List.of("b", "notes.txt"))).contains("stay in its folder", "b, notes.txt");
        assertThat(RuntimeLevelCommand.purgedReply(new LevelFiles.Purged(1, List.of()), trash)).contains("1 folder").doesNotContain("Kept");
        assertThat(RuntimeLevelCommand.purgedReply(new LevelFiles.Purged(2, List.of(trash, trash)), trash)).contains("2 folders", "Kept", "2 entries", Path.of("world/atlantis/trash").toString());
    }

    /**
     * Checks which files of an archive belong to the level.
     */
    @Test
    void ownFilesOfAnArchive() {
        assertThat(List.of("region/r.0.0.mca", "region/c.1.-2.mcc", "poi/r.1.1.mca", "data/raids.dat", "data/mod/a.dat", "atlantis_level.json", "region", "data")).allMatch(LevelFiles::isOwn);
        assertThat(List.of("region/region/r.0.0.mca", "region/notes.txt", "data/region/r.0.0.mca", "data/a/data/raids.dat", "b/region/r.0.0.mca", "notes.txt")).noneMatch(LevelFiles::isOwn);
    }
}
