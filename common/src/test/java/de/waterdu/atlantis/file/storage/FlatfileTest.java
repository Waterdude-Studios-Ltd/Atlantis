package de.waterdu.atlantis.file.storage;

import com.google.gson.TypeAdapter;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.ConfigFixtures;
import de.waterdu.atlantis.file.ReadFailureException;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static de.waterdu.atlantis.file.StorageTestConfigs.awaitUntil;
import static de.waterdu.atlantis.file.StorageTestConfigs.modDir;
import static de.waterdu.atlantis.file.StorageTestConfigs.read;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link Flatfile} storage for single files, AON files and data directories.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class FlatfileTest {

    /**
     * Checks that {@link Flatfile#replace} moves the source over the target.
     *
     * @param dir a temporary directory for the files
     * @throws IOException if a file cannot be written
     */
    @Test
    void replaceOverwritesTheTarget(@TempDir Path dir) throws IOException {
        var source = dir.resolve("a.json.temp");
        var target = dir.resolve("a.json");
        Files.writeString(source, "new");
        Files.writeString(target, "old");

        assertThat(Flatfile.replace(source.toFile(), target.toFile())).isTrue();

        assertThat(target).hasContent("new");
        assertThat(source).doesNotExist();
    }

    /**
     * Checks that a second thread never sees the target missing while {@link Flatfile#replace} runs many times.
     *
     * @param dir a temporary directory for the files
     * @throws Exception if a file cannot be written or the wait for the thread is interrupted
     */
    @Test
    void replaceNeverLeavesTheTargetMissing(@TempDir Path dir) throws Exception {
        var source = dir.resolve("a.json.temp");
        var target = dir.resolve("a.json");
        Files.writeString(target, "0");
        var done = new AtomicBoolean();
        var missing = new AtomicInteger();
        var reader = new Thread(() -> {
            while (!done.get()) {
                if (!Files.exists(target)) {
                    missing.incrementAndGet();
                }
            }
        });
        reader.start();
        try {
            for (var i = 0; i < 2000; i++) {
                Files.writeString(source, Integer.toString(i));
                assertThat(Flatfile.replace(source.toFile(), target.toFile())).isTrue();
            }
        } finally {
            done.set(true);
            reader.join();
        }

        assertThat(missing).hasValue(0);
    }

    /**
     * Waits until a task scheduled after the delayed tasks of a read has run. The cleanup and the rewrites after a
     * read are scheduled one data save delay apart, so this also waits for the tasks that come after the first one.
     *
     * @throws Exception if the wait fails or takes longer than a minute
     */
    private static void awaitScheduledTasks() throws Exception {
        Atlantis.THREAD_POOL.schedule(() -> {}, Settings.get().getDataSaveDelay() * 20).get(60, TimeUnit.SECONDS);
    }

    /**
     * Tests a configuration that is stored in one JSON file.
     */
    @Nested
    @MinecraftBootstrapped
    @ExtendWith(AtlantisTestEnvironment.class)
    class SingleFile {

        /**
         * Checks that an AON config whose path ends in {@code .json} keeps its own file after a read and a write. The
         * migration from an old JSON file must not take the config file for the old file and delete it.
         */
        @Test
        void anAonConfigWithAJsonPathKeepsItsFile() {
            var config = StorageTestConfigs.registerAon(ConfigFixtures.SampleConfiguration.class, "selfref.json", new Flatfile());
            var file = modDir().resolve("selfref.json");

            assertThat(await(config.write())).isTrue();
            assertThat(await(config.read())).isTrue();
            assertThat(await(config.write())).isTrue();

            assertThat(file).exists();
        }

        /**
         * Checks that a write puts the configuration in its file as JSON.
         */
        @Test
        void writesTheConfigurationAsJson() {
            var config = StorageTestConfigs.single(new Flatfile());

            assertThat(await(config.write())).isTrue();

            assertThat(read(file())).contains("\"number\": 1", "\"text\": \"default\"");
        }

        /**
         * Checks that concurrent writes of the configuration all succeed and leave a complete file and no temporary
         * files.
         *
         * @throws IOException if the directory cannot be listed
         */
        @Test
        void concurrentWritesAllSucceedAndLeaveNoTemporaryFiles() throws IOException {
            var config = StorageTestConfigs.single(new Flatfile());
            var writes = new ArrayList<CompletableFuture<Boolean>>();
            for (var i = 0; i < 20; i++) {
                writes.add(config.write());
            }

            for (var write : writes) {
                assertThat(await(write)).isTrue();
            }

            assertThat(read(file())).contains("\"number\": 1", "\"text\": \"default\"");

            try (var files = Files.list(modDir())) {
                assertThat(files.map(path -> path.getFileName().toString())).noneMatch(name -> name.endsWith(".temp"));
            }
        }

        /**
         * Checks that a read loads values that were changed in the file.
         *
         * @throws IOException if the file cannot be written
         */
        @Test
        void readsChangesFromDisk() throws IOException {
            var config = StorageTestConfigs.single(new Flatfile());
            Files.writeString(file(), "{\"number\": 7, \"text\": \"edited\"}");

            assertThat(await(config.read())).isTrue();

            assertThat(StorageTestConfigs.number(config.get())).isEqualTo(7);
        }

        /**
         * Checks that a read of a missing file keeps the default values and creates the file.
         */
        @Test
        void readingAMissingFileKeepsTheDefaults() {
            var config = StorageTestConfigs.single(new Flatfile());

            assertThat(await(config.read(true))).as("nothing was read").isFalse();

            assertThat(StorageTestConfigs.number(config.get())).isEqualTo(1);
            assertThat(file()).as("the file is created for the next write").exists();
        }

        /**
         * Checks that reading a missing file keeps the defaults even when nulls are not skipped, because the new
         * file is empty.
         */
        @Test
        void readingAMissingFileWithoutSkippingNullsKeepsTheDefaults() {
            var config = StorageTestConfigs.single(new Flatfile());

            assertThat(await(config.read(false))).as("nothing was read").isFalse();

            assertThat(config.get()).isNotNull();
            assertThat(StorageTestConfigs.number(config.get())).isEqualTo(1);
        }

        /**
         * Checks that a corrupt file stays as it is, that the default values stay, and that the config records the
         * failure.
         *
         * @throws IOException if the file cannot be written
         */
        @Test
        void corruptFileIsKeptAndRecordedAndDefaultsAreKept() throws IOException {
            var config = StorageTestConfigs.single(new Flatfile());
            Files.writeString(file(), "{\"number\": \"not a number\"}");

            assertThat(await(config.read())).isFalse();

            assertThat(StorageTestConfigs.number(config.get())).isEqualTo(1);
            assertThat(read(file())).contains("not a number");
            assertThat(config.hasReadFailures()).isTrue();
            assertThat(config.readFailures()).containsOnlyKeys("sampleconfiguration.json");
        }

        /**
         * Checks that a write after a failed read, such as the write of the defaults after the first read, does not
         * replace the corrupt file.
         *
         * @throws IOException if the file cannot be written
         */
        @Test
        void aWriteDoesNotReplaceACorruptFile() throws IOException {
            var config = StorageTestConfigs.single(new Flatfile());
            Files.writeString(file(), "{\"number\": \"not a number\"}");
            await(config.read());

            assertThat(await(config.write())).isFalse();

            assertThat(read(file())).contains("not a number");
        }

        /**
         * Checks that a reload through {@link AtlantisConfig#reload} reports a file that failed to read, and that the
         * mod is not loading after the reload.
         *
         * @throws IOException if the file cannot be written
         */
        @Test
        void aReloadReportsAFileThatFailedToRead() throws IOException {
            StorageTestConfigs.single(new Flatfile());
            var classes = java.util.List.of(ConfigFixtures.SampleConfiguration.class);
            Files.writeString(file(), "{\"number\": \"not a number\"}");

            assertThat(await(AtlantisConfig.reload(StorageTestConfigs.MOD, classes))).isFalse();

            Files.writeString(file(), "{\"number\": 3}");

            assertThat(await(AtlantisConfig.reload(StorageTestConfigs.MOD, classes))).isTrue();
            assertThat(AtlantisConfig.isLoading(StorageTestConfigs.MOD)).isFalse();
            assertThat(await(AtlantisConfig.loaded(StorageTestConfigs.MOD))).isTrue();
        }

        /**
         * Checks that a read of a fixed file clears the failure, and that writes work again.
         *
         * @throws IOException if the file cannot be written
         */
        @Test
        void aFixedFileReadsAndClearsTheFailure() throws IOException {
            var config = StorageTestConfigs.single(new Flatfile());
            Files.writeString(file(), "{\"number\": \"not a number\"}");
            await(config.read());
            Files.writeString(file(), "{\"number\": 5, \"text\": \"fixed\"}");

            assertThat(await(config.read())).isTrue();

            assertThat(config.readFailures()).isEmpty();
            assertThat(StorageTestConfigs.number(config.get())).isEqualTo(5);
            assertThat(await(config.write())).isTrue();
        }

        /**
         * @return the path of the configuration file in the mod directory
         */
        private static Path file() {
            return modDir().resolve("sampleconfiguration.json");
        }
    }

    /**
     * Tests a configuration that is stored in an AON file with comments.
     */
    @Nested
    @MinecraftBootstrapped
    @ExtendWith(AtlantisTestEnvironment.class)
    class Aon {

        /**
         * Checks that a write puts the comments and the values in the file.
         */
        @Test
        void writesComments() {
            var config = StorageTestConfigs.aon(new Flatfile());

            await(config.write());

            assertThat(read(file())).contains("# Sample AON file", "# Second line", "# How many things", "count: 3");
        }

        /**
         * Checks that a read loads an edited value, and that the next write keeps the comments.
         *
         * @throws IOException if the file cannot be written
         */
        @Test
        void readsAnEditedFileAndKeepsItsComments() throws IOException {
            var config = StorageTestConfigs.aon(new Flatfile());
            await(config.write());
            Files.writeString(file(), read(file()).replace("count: 3", "count: 9"));

            assertThat(await(config.read())).isTrue();
            assertThat(StorageTestConfigs.count(config.get())).isEqualTo(9);

            await(config.write());
            assertThat(read(file())).contains("# Sample AON file", "# How many things", "count: 9");
        }

        /**
         * Checks that a JSON file with the same name is read, then replaced by an AON file on the next write.
         *
         * @throws IOException if the file cannot be written
         */
        @Test
        void migratesAnExistingJsonFile() throws IOException {
            var config = StorageTestConfigs.aon(new Flatfile());
            var json = modDir().resolve("commented.json");
            Files.writeString(json, "{\"count\": 5}");

            assertThat(await(config.read())).isTrue();
            assertThat(StorageTestConfigs.count(config.get())).isEqualTo(5);

            await(config.write());
            assertThat(read(file())).contains("count: 5");
            assertThat(json).doesNotExist();
        }

        /**
         * Checks that a write before the first read keeps the old JSON file, so that a later read still migrates its
         * values.
         *
         * @throws IOException if the JSON file cannot be written
         */
        @Test
        void aWriteBeforeTheFirstReadKeepsTheJsonFile() throws IOException {
            var config = StorageTestConfigs.aon(new Flatfile());
            var json = modDir().resolve("commented.json");
            Files.writeString(json, "{\"count\": 5}");

            assertThat(await(config.write())).isTrue();
            assertThat(json).exists();
            assertThat(read(file())).isNotBlank();

            assertThat(await(config.read())).isTrue();
            assertThat(StorageTestConfigs.count(config.get())).isEqualTo(5);

            await(config.write());
            assertThat(read(file())).contains("count: 5");
            assertThat(json).doesNotExist();
        }

        /**
         * @return the path of the AON file in the mod directory
         */
        private static Path file() {
            return modDir().resolve("commented.aon");
        }
    }

    /**
     * Tests data that is stored as one JSON file per instance in a directory.
     */
    @Nested
    @MinecraftBootstrapped
    @ExtendWith(AtlantisTestEnvironment.class)
    class DataFiles {

        /**
         * Checks that a specific write puts one instance in its own file and leaves no temporary file.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void writeSpecificWritesOneFilePerInstance() throws InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(4);

            assertThat(await(config.storage().writeSpecific(config, data))).isTrue();

            assertThat(read(file(data.uuid().toString()))).contains("\"value\": 4");
            assertThat(dir().resolve(data.uuid() + ".json.temp")).doesNotExist();
        }

        /**
         * Checks that a full write, whose snapshot is older than a later specific write, does not replace the newer
         * file when its delayed write runs last.
         *
         * @throws InterruptedException if the wait for a write is interrupted
         */
        @Test
        void anOldFullWriteDoesNotReplaceANewerWrite() throws InterruptedException {
            var delay = Settings.get().getDataSaveDelay();
            Settings.get().setDataSaveDelay(500);
            try {
                var config = StorageTestConfigs.data(new Flatfile());
                var data = StorageTestConfigs.newData(1);
                config.put(data);

                var full = config.storage().write(config);
                data.value = 2;
                assertThat(await(config.storage().writeSpecific(config, data))).isTrue();

                assertThat(await(full)).isTrue();
                assertThat(read(file(data.uuid().toString()))).contains("\"value\": 2");
            } finally {
                Settings.get().setDataSaveDelay(delay);
            }
        }

        /**
         * Checks that concurrent writes of the same instance all succeed, one after the other, and leave a valid file
         * and no temporary files.
         *
         * @throws InterruptedException if the wait for the writes is interrupted
         * @throws IOException if the directory cannot be listed
         */
        @Test
        void concurrentWritesOfOneInstanceAllSucceed() throws InterruptedException, IOException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(0);
            var writes = new ArrayList<CompletableFuture<Boolean>>();
            for (var i = 0; i < 50; i++) {
                writes.add(config.storage().writeSpecific(config, data));
            }

            for (var write : writes) {
                assertThat(await(write)).isTrue();
            }

            assertThat(read(file(data.uuid().toString()))).contains("\"value\": 0");

            try (var files = Files.list(dir())) {
                assertThat(files.map(path -> path.getFileName().toString())).noneMatch(name -> name.endsWith(".temp"));
            }
        }

        /**
         * Checks that a specific write completes with {@code false} when serialization throws an error that is not
         * an exception.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void writeSpecificCompletesWhenSerializationThrowsAnError() throws InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());

            assertThat(await(config.storage().writeSpecific(config, new UnwritableData()))).isFalse();
        }

        /**
         * Checks that a failed first write of an instance leaves no empty file behind.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void aFailedFirstWriteLeavesNoEmptyFile() throws InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = new UnwritableData();

            assertThat(await(config.storage().writeSpecific(config, data))).isFalse();

            assertThat(file(data.uuid().toString())).doesNotExist();
        }

        /**
         * Checks that a full write puts every instance in its file.
         */
        @Test
        void writeWritesEveryInstance() {
            var config = StorageTestConfigs.data(new Flatfile());
            var first = StorageTestConfigs.newData(1);
            var second = StorageTestConfigs.newData(2);
            config.put(first);
            config.put(second);

            assertThat(await(config.write())).isTrue();

            awaitUntil("both data files are written", () ->
                    read(file(first.uuid().toString())).contains("\"value\": 1") && read(file(second.uuid().toString())).contains("\"value\": 2"));
        }

        /**
         * Checks that a full write completes only after every file is written.
         */
        @Test
        void writeCompletesAfterEveryFileIsWritten() {
            var config = StorageTestConfigs.data(new Flatfile());
            var all = new ArrayList<ConfigFixtures.SampleData>();
            for (var i = 0; i < 5; i++) {
                var data = StorageTestConfigs.newData(i);
                config.put(data);
                all.add(data);
            }

            assertThat(await(config.storage().write(config))).isTrue();

            for (var data : all) {
                assertThat(read(file(data.uuid().toString()))).contains("\"value\": " + data.value);
            }
        }

        /**
         * Checks that a full write completes with {@code false} if one of its writes fails.
         */
        @Test
        void writeIsFalseWhenOneWriteFails() {
            var config = StorageTestConfigs.data(new Flatfile());
            config.put(StorageTestConfigs.newData(1));
            config.putUnsafe(new UnwritableData(), true);

            assertThat(await(config.storage().write(config))).isFalse();
        }

        /**
         * Checks that a full write with no instances completes with {@code true}.
         */
        @Test
        void writeWithNothingToWriteCompletes() {
            var config = StorageTestConfigs.data(new Flatfile());

            assertThat(await(config.write())).isTrue();
        }

        /**
         * Checks that a full read loads every file in the directory.
         *
         * @throws InterruptedException if the wait for a write is interrupted
         */
        @Test
        void readLoadsEveryFileInTheDirectory() throws InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());
            var first = StorageTestConfigs.newData(1);
            var second = StorageTestConfigs.newData(2);
            await(config.storage().writeSpecific(config, first));
            await(config.storage().writeSpecific(config, second));

            assertThat(await(config.read())).isTrue();

            assertThat(config.all()).containsExactlyInAnyOrder(first, second);
            assertThat(StorageTestConfigs.value(config.now(second.uuid()))).isEqualTo(2);
        }

        /**
         * Checks that a second read of AON data does not write the files again. The file names in memory must use
         * the {@code .aon} extension, or each file looks new to the read.
         *
         * @throws Exception if a file cannot be changed or a wait fails
         */
        @Test
        void readingAonDataAgainDoesNotRewriteTheFiles() throws Exception {
            var config = StorageTestConfigs.aonData(new Flatfile());
            var data = StorageTestConfigs.newData(6);
            await(config.storage().writeSpecific(config, data));
            assertThat(await(config.read())).isTrue();
            var file = dir().resolve(data.uuid() + ".aon");
            var old = FileTime.fromMillis(0);
            Files.setLastModifiedTime(file, old);

            assertThat(await(config.read())).isTrue();

            awaitScheduledTasks();
            assertThat(Files.getLastModifiedTime(file)).isEqualTo(old);
        }

        /**
         * Checks that a read by UUID loads one file and puts the instance in the config.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void readFromUuidLoadsOneFile() throws InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(3);
            await(config.storage().writeSpecific(config, data));

            var read = await(config.storage().readFromUUID(config, data.uuid()));

            assertThat(read).isEqualTo(data);
            assertThat(config.uuidDataMap()).containsKey(data.uuid());
        }

        /**
         * Checks that a read by UUID of a corrupt file fails with a {@link ReadFailureException}, records the file,
         * keeps its bytes, and that a save of new data for the UUID does not replace it.
         *
         * @throws Exception if the file cannot be written or read
         */
        @Test
        void aCorruptFileReadFromUuidStaysAsItIs() throws Exception {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(3);
            var corrupt = file(data.uuid().toString());
            Files.writeString(corrupt, "{\"value\": \"oops\"}");
            var bytes = Files.readAllBytes(corrupt);

            var read = config.storage().readFromUUID(config, data.uuid());

            assertThat(read).failsWithin(60, TimeUnit.SECONDS).withThrowableThat().havingCause().isInstanceOf(ReadFailureException.class);
            assertThat(config.readFailures()).containsOnlyKeys(modDir().relativize(corrupt).toString());
            assertThat(config.uuidDataMap()).doesNotContainKey(data.uuid());
            assertThat(await(config.storage().writeSpecific(config, data))).isFalse();
            awaitScheduledTasks();
            assertThat(Files.readAllBytes(corrupt)).isEqualTo(bytes);
            try (var files = Files.list(dir())) {
                assertThat(files.map(path -> path.getFileName().toString())).containsExactly(data.uuid() + ".json");
            }
        }

        /**
         * Checks that a corrupt file that a person fixed reads again, and that its failure is no longer recorded.
         *
         * @throws IOException if the file cannot be written
         */
        @Test
        void aFixedFileReadsAgain() throws IOException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(3);
            var file = file(data.uuid().toString());
            Files.writeString(file, "{\"value\": \"oops\"}");
            assertThat(config.storage().readFromUUID(config, data.uuid())).failsWithin(60, TimeUnit.SECONDS);

            Files.writeString(file, "{\"uuid\": \"" + data.uuid() + "\", \"value\": 4}");

            assertThat(StorageTestConfigs.value(await(config.storage().readFromUUID(config, data.uuid())))).isEqualTo(4);
            assertThat(config.readFailures()).isEmpty();
        }

        /**
         * Checks that a corrupt file that a person removed no longer stops a save of the instance.
         *
         * @throws Exception if the file cannot be written or removed
         */
        @Test
        void aRemovedCorruptFileNoLongerStopsASave() throws Exception {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(3);
            var file = file(data.uuid().toString());
            Files.writeString(file, "{\"value\": \"oops\"}");
            assertThat(config.storage().readFromUUID(config, data.uuid())).failsWithin(60, TimeUnit.SECONDS);

            Files.delete(file);

            assertThat(await(config.storage().writeSpecific(config, data))).isTrue();
            assertThat(read(file)).contains("\"value\": 3");
            assertThat(config.readFailures()).isEmpty();
        }

        /**
         * Checks that player data whose file fails to read is not replaced by new data: the read of the instance
         * fails, the blocking read gives {@code null}, and new data that code makes for the player is not saved over
         * the file.
         *
         * @throws Exception if the file cannot be written or read
         */
        @Test
        void playerDataWithACorruptFileIsNotReplaced() throws Exception {
            var config = StorageTestConfigs.register(ConfigFixtures.SamplePlayerData.class, "players", new Flatfile());
            var uuid = UUID.randomUUID();
            var file = modDir().resolve("players/" + uuid + ".json");
            Files.writeString(file, "{\"uuid\": \"" + uuid + "\", \"value\": [");
            var bytes = Files.readAllBytes(file);

            assertThat(config.get(uuid)).failsWithin(60, TimeUnit.SECONDS);
            assertThat(config.now(uuid)).isNull();
            var created = new ConfigFixtures.SamplePlayerData(uuid);
            config.put(created);

            assertThat(await(config.write(created, true))).isFalse();
            awaitScheduledTasks();
            assertThat(Files.readAllBytes(file)).isEqualTo(bytes);
        }

        /**
         * Checks that a read by UUID gives the instance that is already in memory, not the copy from the file.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void readFromUuidGivesTheInstanceInMemory() throws InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(3);
            await(config.storage().writeSpecific(config, data));
            config.put(data);

            assertThat(await(config.storage().readFromUUID(config, data.uuid()))).isSameAs(data);
        }

        /**
         * Checks that a read by UUID runs on the calling thread, so that a caller that waits for it cannot wait for a
         * thread that waits for the caller.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void aReadRunsOnTheCallingThread() throws InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(3);
            await(config.storage().writeSpecific(config, data));
            config.clearAll();

            assertThat(config.storage().readFromUUID(config, data.uuid()).isDone()).isTrue();
        }

        /**
         * Checks that a read by UUID that starts on a thread of {@link Atlantis#THREAD_POOL} runs directly, so that a
         * pool task that waits for it cannot block the pool.
         *
         * @throws Exception if the pool task fails
         */
        @Test
        void aReadOnAPoolThreadRunsDirectly() throws Exception {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(3);
            await(config.storage().writeSpecific(config, data));
            config.clearAll();

            var doneAtOnce = Atlantis.THREAD_POOL.submit(() -> config.storage().readFromUUID(config, data.uuid()).isDone(), false).get(60, TimeUnit.SECONDS);

            assertThat(doneAtOnce).isTrue();
        }

        /**
         * Checks that a read by UUID finds a file in the subdirectory from its {@code dir()}.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void readFromUuidFindsAFileInASubdirectory() throws InterruptedException {
            var config = StorageTestConfigs.register(ConfigFixtures.SampleGroupedData.class, "groupeddata", new Flatfile());
            var data = new ConfigFixtures.SampleGroupedData();
            data.value = 6;
            await(config.storage().writeSpecific(config, data));
            assertThat(modDir().resolve("groupeddata/group/" + data.uuid() + ".json")).exists();

            var read = await(config.storage().readFromUUID(config, data.uuid()));

            assertThat(read).isNotNull();
            assertThat(StorageTestConfigs.value(read)).isEqualTo(6);
        }

        /**
         * Checks that a read by UUID still finds a file in a subdirectory that a write created after an earlier read
         * found no subdirectories.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void readFromUuidFindsAFileInASubdirectoryCreatedLater() throws InterruptedException {
            var config = StorageTestConfigs.register(ConfigFixtures.SampleGroupedData.class, "lategroupeddata", new Flatfile());
            assertThat(await(config.storage().readFromUUID(config, UUID.randomUUID()))).isNull();
            var data = new ConfigFixtures.SampleGroupedData();
            data.value = 8;
            await(config.storage().writeSpecific(config, data));
            config.evict(data.uuid());

            var read = await(config.storage().readFromUUID(config, data.uuid()));

            assertThat(read).isNotNull();
            assertThat(StorageTestConfigs.value(read)).isEqualTo(8);
        }

        /**
         * Checks that a write of an instance that moved to another file removes its old file, so that the next start
         * cannot read the old state.
         *
         * @throws InterruptedException if the wait for a write is interrupted
         */
        @Test
        void aMovedInstanceRemovesItsOldFile() throws InterruptedException {
            var config = StorageTestConfigs.register(ConfigFixtures.MovableData.class, "movable", new Flatfile());
            var data = new ConfigFixtures.MovableData();
            await(config.storage().writeSpecific(config, data));
            var first = modDir().resolve("movable/first/" + data.uuid() + ".json");
            assertThat(first).exists();

            data.folder = "second";
            await(config.storage().writeSpecific(config, data));

            assertThat(modDir().resolve("movable/second/" + data.uuid() + ".json")).exists();
            awaitUntil("the old file is removed", () -> !Files.exists(first));
        }

        /**
         * Checks that a delete of an instance that moved to another file since its last write removes its old file
         * too, so that the next start does not load the deleted instance.
         *
         * @throws InterruptedException if the wait for a write is interrupted
         */
        @Test
        void aDeleteAfterAMoveRemovesTheOldFile() throws InterruptedException {
            var config = StorageTestConfigs.register(ConfigFixtures.MovableData.class, "moved_deleted", new Flatfile());
            var data = new ConfigFixtures.MovableData();
            config.put(data);
            await(config.storage().writeSpecific(config, data));
            var first = modDir().resolve("moved_deleted/first/" + data.uuid() + ".json");
            assertThat(first).exists();
            data.folder = "second";

            assertThat(await(config.remove(data.uuid()))).isSameAs(data);

            assertThat(first).doesNotExist();
            assertThat(await(config.read())).isTrue();
            assertThat(config.all()).isEmpty();
        }

        /**
         * Checks that a slow write of an instance from before it moved to another file does not remove the file of a
         * newer write.
         *
         * @throws Exception if a wait fails
         */
        @Test
        void aSlowWriteFromBeforeAMoveDoesNotWin() throws Exception {
            var config = StorageTestConfigs.register(ConfigFixtures.MovableData.class, "moved_slow", new Flatfile());
            var data = new ConfigFixtures.MovableData();
            config.put(data);
            var first = modDir().resolve("moved_slow/first/" + data.uuid() + ".json");
            var second = modDir().resolve("moved_slow/second/" + data.uuid() + ".json");
            var lock = Flatfile.lockOf(first.toFile());
            CompletableFuture<Boolean> slow;
            CompletableFuture<Boolean> newer;
            lock.lock();
            try {
                slow = config.storage().writeSpecific(config, data);
                awaitUntil("the first write waits for its file", lock::hasQueuedThreads);
                data.folder = "second";
                data.value = 2;
                newer = config.storage().writeSpecific(config, data);
                Thread.sleep(300);
            } finally {
                lock.unlock();
            }

            assertThat(await(slow)).isTrue();
            assertThat(await(newer)).isTrue();
            awaitUntil("the old file is removed", () -> !Files.exists(first));
            assertThat(read(second)).contains("\"value\": 2");
        }

        /**
         * Checks that a callback on the write of a moved instance runs after its old file is gone, so that a read there
         * cannot find the old file.
         *
         * @throws InterruptedException if a write is interrupted
         */
        @Test
        void aMoveEndsBeforeTheCallbacks() throws InterruptedException {
            var config = StorageTestConfigs.register(ConfigFixtures.MovableData.class, "moved_callback", new Flatfile());
            var data = new ConfigFixtures.MovableData();
            config.put(data);
            assertThat(await(config.storage().writeSpecific(config, data))).isTrue();
            var first = modDir().resolve("moved_callback/first/" + data.uuid() + ".json");
            assertThat(first).exists();

            data.folder = "second";
            var lock = Flatfile.lockOf(modDir().resolve("moved_callback/second/" + data.uuid() + ".json").toFile());
            lock.lock();
            var oldFile = config.storage().writeSpecific(config, data).thenApply(written -> Files.exists(first));
            lock.unlock();

            assertThat(await(oldFile)).isFalse();
        }

        /**
         * Checks that a write of an instance whose directory leaves the data directory fails and writes no file.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void aDirectoryThatLeavesTheDataDirectoryIsRefused() throws InterruptedException {
            var config = StorageTestConfigs.register(ConfigFixtures.MovableData.class, "contained", new Flatfile());
            var data = new ConfigFixtures.MovableData();
            data.folder = "../escaped";

            assertThat(await(config.storage().writeSpecific(config, data))).isFalse();

            assertThat(modDir().resolve("escaped/" + data.uuid() + ".json")).doesNotExist();
        }

        /**
         * Checks that a read by a name that leaves the data directory reads nothing.
         *
         * @throws IOException if the file outside the data directory cannot be written
         */
        @Test
        void aReadByANameThatLeavesTheDataDirectoryReadsNothing() throws IOException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(3);
            Files.createDirectories(dir());
            Files.writeString(dir().resolveSibling("outside.json"), "{\"uuid\": \"" + data.uuid() + "\", \"value\": 3}");

            assertThat(await(config.storage().readFromName(config, "../outside"))).isNull();
        }

        /**
         * Checks which names can be one part of a path in the data directory.
         */
        @Test
        void onlyPlainNamesAreSafe() {
            assertThat(Flatfile.isSafeName("player")).isTrue();
            assertThat(Flatfile.isSafeName("a.b-c_d")).isTrue();
            assertThat(Flatfile.isSafeName("")).isFalse();
            assertThat(Flatfile.isSafeName(".")).isFalse();
            assertThat(Flatfile.isSafeName("..")).isFalse();
            assertThat(Flatfile.isSafeName("a/b")).isFalse();
            assertThat(Flatfile.isSafeName("a\\b")).isFalse();
            assertThat(Flatfile.isSafeName("C:")).isFalse();
            assertThat(Flatfile.isSafeName("a\0b")).isFalse();
            assertThat(Flatfile.isSafeName(null)).isFalse();
        }

        /**
         * Checks that a full read keeps the newer of two files that hold the same instance.
         *
         * @throws Exception if a file cannot be written or a wait fails
         */
        @Test
        void aReadKeepsTheNewerOfTwoFilesWithTheSameUuid() throws Exception {
            var config = StorageTestConfigs.register(ConfigFixtures.MovableData.class, "duplicated", new Flatfile());
            var data = new ConfigFixtures.MovableData();
            data.value = 1;
            await(config.storage().writeSpecific(config, data));
            var older = modDir().resolve("duplicated/first/" + data.uuid() + ".json");
            var newer = Files.createDirectories(modDir().resolve("duplicated/second")).resolve(data.uuid() + ".json");
            Files.writeString(newer, read(older).replace("\"value\": 1", "\"value\": 2").replace("\"folder\": \"first\"", "\"folder\": \"second\""));
            Files.setLastModifiedTime(older, FileTime.fromMillis(1_000_000L));
            Files.setLastModifiedTime(newer, FileTime.fromMillis(2_000_000L));

            assertThat(await(config.read())).isTrue();

            assertThat(StorageTestConfigs.value(config.now(data.uuid()))).isEqualTo(2);
        }

        /**
         * Checks that a read by name finds an instance whose file is named after its UUID.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void readFromNameFindsAFileNamedAfterTheUuid() throws InterruptedException {
            var config = StorageTestConfigs.register(ConfigFixtures.SampleNamedData.class, "named", new Flatfile());
            var data = new ConfigFixtures.SampleNamedData(UUID.randomUUID(), "steve");
            await(config.storage().writeSpecific(config, data));
            await(config.storage().writeSpecific(config, new ConfigFixtures.SampleNamedData(UUID.randomUUID(), "alex")));
            assertThat(modDir().resolve("named/" + data.identifier() + ".json")).exists();

            var read = await(config.storage().readFromName(config, "steve"));

            assertThat(read).isEqualTo(data);
            assertThat(await(config.storage().readFromName(config, "nobody"))).isNull();
        }

        /**
         * Checks that a read by name of a corrupt file fails with a {@link ReadFailureException}, records the file and
         * keeps its bytes.
         *
         * @throws IOException if the file cannot be written or read
         */
        @Test
        void aCorruptFileReadFromNameStaysAsItIs() throws IOException {
            var config = StorageTestConfigs.register(ConfigFixtures.SampleNamedData.class, "named", new Flatfile());
            var corrupt = modDir().resolve("named/bob.json");
            Files.writeString(corrupt, "{\"value\": \"oops\"}");
            var bytes = Files.readAllBytes(corrupt);

            var read = config.storage().readFromName(config, "bob");

            assertThat(read).failsWithin(60, TimeUnit.SECONDS).withThrowableThat().havingCause().isInstanceOf(ReadFailureException.class);
            assertThat(config.readFailures()).containsOnlyKeys(modDir().relativize(corrupt).toString());
            assertThat(Files.readAllBytes(corrupt)).isEqualTo(bytes);
            assertThat(modDir().resolve("named/bob.json.invalid")).doesNotExist();
        }

        /**
         * Checks that a full read does not read a file without the data file extension, even if it holds data, and
         * keeps it.
         *
         * @throws IOException if the file cannot be written
         */
        @Test
        void aFileWithAnotherExtensionIsNotRead() throws IOException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(3);
            Files.createDirectories(dir());
            var other = dir().resolve(data.uuid() + ".json.old");
            Files.writeString(other, "{\"uuid\": \"" + data.uuid() + "\", \"value\": 3}");

            assertThat(await(config.read())).isTrue();

            assertThat(config.all()).isEmpty();
            assertThat(other).exists();
        }

        /**
         * Checks that a full read skips a corrupt file, completes with {@code false}, records the file, and that the
         * cleanup after the read keeps the file.
         *
         * @throws Exception if a file cannot be written or a wait fails
         */
        @Test
        void corruptFileIsSkippedAndKeptWhenReadingTheDirectory() throws Exception {
            var config = StorageTestConfigs.data(new Flatfile());
            var good = StorageTestConfigs.newData(1);
            await(config.storage().writeSpecific(config, good));
            var corrupt = file("corrupt");
            Files.writeString(corrupt, "{\"value\": \"oops\"}");

            assertThat(await(config.read())).isFalse();

            assertThat(config.all()).containsExactly(good);
            assertThat(config.readFailures()).containsOnlyKeys(modDir().relativize(corrupt).toString());
            awaitScheduledTasks();
            assertThat(read(corrupt)).contains("oops");
            assertThat(dir().resolve("corrupt.json.invalid")).doesNotExist();
        }

        /**
         * Checks that a new instance whose file is a corrupt file that failed to read does not replace that file.
         *
         * @throws Exception if a file cannot be written or a wait fails
         */
        @Test
        void aWriteDoesNotReplaceACorruptDataFile() throws Exception {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(1);
            var corrupt = file(data.uuid().toString());
            Files.writeString(corrupt, "{\"value\": \"oops\"}");
            await(config.read());

            assertThat(await(config.storage().writeSpecific(config, data))).isFalse();

            assertThat(read(corrupt)).contains("oops");
        }

        /**
         * Checks that a full read ignores a stale temporary file, so that an instance without a real file is not
         * loaded from it.
         *
         * @throws IOException if the file cannot be written
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void staleTemporaryFileIsNotReadAsData() throws IOException, InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());
            var kept = StorageTestConfigs.newData(1);
            var stale = StorageTestConfigs.newData(9);
            await(config.storage().writeSpecific(config, kept));
            await(config.storage().writeSpecific(config, stale));
            var temp = dir().resolve(stale.uuid() + ".json.temp");
            Files.move(file(stale.uuid().toString()), temp);

            assertThat(await(config.read())).isTrue();

            assertThat(config.all()).containsExactly(kept);
            assertThat(temp).exists();
        }

        /**
         * Checks that a remove moves the file of the instance to the {@code bin} directory of Atlantis.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void removeMovesTheFileToTheErrorBin() throws InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(1);
            config.put(data);
            await(config.storage().writeSpecific(config, data));

            assertThat(await(config.remove(data.uuid()))).isSameAs(data);

            var bin = AtlantisConfig.dirOf(Atlantis.ID).toPath().resolve("bin");
            var backup = bin.resolve(data.uuid() + ".json_" + StorageTestConfigs.MOD + "_" + config.key() + ".backup");
            awaitUntil("the file is moved to the error bin", () -> Files.exists(backup));
            assertThat(file(data.uuid().toString())).doesNotExist();
            assertThat(config.all()).isEmpty();
        }

        /**
         * Checks that a write of a deleted instance, for example a late write that still holds the instance, does
         * not create its file again.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void aLateWriteDoesNotUndoADelete() throws InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(1);
            config.put(data);
            await(config.storage().writeSpecific(config, data));
            await(config.remove(data.uuid()));

            assertThat(await(config.storage().writeSpecific(config, data))).isFalse();

            assertThat(file(data.uuid().toString())).doesNotExist();
        }

        /**
         * Checks that an instance that is put in memory again after a delete is written again.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void aDeletedInstanceThatIsPutAgainIsWritten() throws InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(1);
            config.put(data);
            await(config.storage().writeSpecific(config, data));
            await(config.remove(data.uuid()));
            config.put(data);

            assertThat(await(config.storage().writeSpecific(config, data))).isTrue();

            assertThat(file(data.uuid().toString())).exists();
        }

        /**
         * @return the path of the data directory in the mod directory
         */
        private static Path dir() {
            return modDir().resolve("sampledata");
        }

        /**
         * Gets the path of a data file in the data directory.
         *
         * @param identifier the file name without the {@code .json} extension
         * @return the path of the file
         */
        private static Path file(String identifier) {
            return dir().resolve(identifier + ".json");
        }
    }

    /**
     * Tests the cleanup of data files that a full read runs after it loads the directory.
     */
    @Nested
    @MinecraftBootstrapped
    @ExtendWith(AtlantisTestEnvironment.class)
    class CleanFolder {

        /**
         * Checks that a file whose name does not match the identifier of its instance is moved to the {@code bin}
         * directory of Atlantis, and that the instance stays in memory.
         *
         * @throws IOException if the file cannot be written
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void aMisnamedFileGoesToTheErrorBinAndItsInstanceStaysLoaded() throws IOException, InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(5);
            await(config.storage().writeSpecific(config, data));
            Files.move(dir().resolve(data.uuid() + ".json"), dir().resolve("misnamed.json"));

            assertThat(await(config.read())).isTrue();

            awaitUntil("the misnamed file is moved to the error bin", () -> Files.exists(backup(config, "misnamed.json")));
            assertThat(dir().resolve("misnamed.json")).doesNotExist();
            assertThat(StorageTestConfigs.value(config.now(data.uuid()))).isEqualTo(5);
        }

        /**
         * Checks that the files of loaded instances stay after the cleanup.
         *
         * @throws Exception if a file cannot be written or a wait fails
         */
        @Test
        void filesOfLoadedInstancesAreKept() throws Exception {
            var config = StorageTestConfigs.data(new Flatfile());
            var first = StorageTestConfigs.newData(1);
            var second = StorageTestConfigs.newData(2);
            await(config.storage().writeSpecific(config, first));
            await(config.storage().writeSpecific(config, second));
            Files.writeString(dir().resolve("corrupt.json"), "{\"value\": \"oops\"}");

            assertThat(await(config.read())).isFalse();

            awaitScheduledTasks();
            assertThat(dir().resolve(first.uuid() + ".json")).exists();
            assertThat(dir().resolve(second.uuid() + ".json")).exists();
            assertThat(dir().resolve("corrupt.json")).exists();
        }

        /**
         * Checks that a file that reads, but whose instance is not in memory, stays after the cleanup. Its instance can
         * have been evicted, or a put listener can have kept it out.
         *
         * @throws Exception if a file cannot be written or a wait fails
         */
        @Test
        void readableFilesOfInstancesNotInMemoryAreKept() throws Exception {
            var config = StorageTestConfigs.data(new Flatfile());
            var outside = StorageTestConfigs.newData(7);
            await(config.storage().writeSpecific(config, outside));
            config.addPutListener(data -> data.uuid().equals(outside.uuid()));

            assertThat(await(config.read())).isTrue();

            awaitScheduledTasks();
            assertThat(config.uuidDataMap()).doesNotContainKey(outside.uuid());
            assertThat(dir().resolve(outside.uuid() + ".json")).exists();
        }

        /**
         * Checks that hidden files, temporary files and files without the data file extension stay after the
         * cleanup.
         *
         * @throws Exception if a file cannot be written or a wait fails
         */
        @Test
        void hiddenTemporaryAndForeignFilesAreKept() throws Exception {
            var config = StorageTestConfigs.data(new Flatfile());
            var hidden = dir().resolve(".hidden.json");
            var temp = dir().resolve("pending.json.temp");
            var foreign = dir().resolve("notes.txt");
            Files.writeString(hidden, "hidden");
            Files.writeString(temp, "partial");
            Files.writeString(foreign, "notes");

            assertThat(await(config.read())).isTrue();

            awaitScheduledTasks();
            assertThat(hidden).exists();
            assertThat(temp).exists();
            assertThat(foreign).exists();
        }

        /**
         * Checks that the cleanup also goes through subdirectories.
         *
         * @throws IOException if the file cannot be written
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void staleFilesInSubdirectoriesGoToTheErrorBin() throws IOException, InterruptedException {
            var config = StorageTestConfigs.data(new Flatfile());
            var data = StorageTestConfigs.newData(5);
            await(config.storage().writeSpecific(config, data));
            var sub = Files.createDirectories(dir().resolve("sub"));
            Files.copy(dir().resolve(data.uuid() + ".json"), sub.resolve("substale.json"));

            assertThat(await(config.read())).isTrue();

            awaitUntil("the file in the subdirectory is moved to the error bin", () -> Files.exists(backup(config, "substale.json")));
            assertThat(sub.resolve("substale.json")).doesNotExist();
        }

        /**
         * Checks that the cleanup keeps a corrupt file in a subdirectory.
         *
         * @throws Exception if a file cannot be written or a wait fails
         */
        @Test
        void corruptFilesInSubdirectoriesAreKept() throws Exception {
            var config = StorageTestConfigs.data(new Flatfile());
            var sub = Files.createDirectories(dir().resolve("sub"));
            Files.writeString(sub.resolve("corrupt.json"), "{\"value\": \"oops\"}");

            assertThat(await(config.read())).isFalse();

            awaitScheduledTasks();
            assertThat(sub.resolve("corrupt.json")).exists();
            assertThat(config.readFailures()).containsOnlyKeys(modDir().relativize(sub.resolve("corrupt.json")).toString());
        }

        /**
         * Checks that AON data files of loaded instances stay after the cleanup. The file names use the {@code .aon} extension of the config.
         *
         * @throws Exception if a file cannot be written or a wait fails
         */
        @Test
        void aonFilesOfLoadedInstancesAreKept() throws Exception {
            var config = StorageTestConfigs.aonData(new Flatfile());
            var data = StorageTestConfigs.newData(3);
            await(config.storage().writeSpecific(config, data));
            var file = dir().resolve(data.uuid() + ".aon");
            assertThat(file).exists();

            assertThat(await(config.read())).isTrue();

            awaitScheduledTasks();
            assertThat(file).exists();
            assertThat(StorageTestConfigs.value(config.now(data.uuid()))).isEqualTo(3);
        }

        /**
         * Checks that the cleanup keeps a corrupt file byte for byte, and that no file goes to the error bin or gets
         * another name.
         *
         * @throws Exception if a file cannot be written or a wait fails
         */
        @Test
        void aCorruptFileKeepsItsBytesAndItsName() throws Exception {
            var config = StorageTestConfigs.data(new Flatfile());
            var corrupt = Files.createDirectories(dir()).resolve("corrupt.json");
            Files.writeString(corrupt, "{\"value\": \"oops\"}");
            var bytes = Files.readAllBytes(corrupt);

            assertThat(await(config.read())).isFalse();
            assertThat(await(config.read())).isFalse();

            awaitScheduledTasks();
            assertThat(Files.readAllBytes(corrupt)).isEqualTo(bytes);
            assertThat(backup(config, "corrupt.json")).doesNotExist();
            try (var files = Files.list(dir())) {
                assertThat(files.map(path -> path.getFileName().toString())).containsExactly("corrupt.json");
            }
        }

        /**
         * Gets the path that a file of the config gets in the {@code bin} directory of Atlantis.
         *
         * @param config the config of the file
         * @param name the name of the file
         * @return the path in the error bin
         */
        private static Path backup(de.waterdu.atlantis.file.Config<?> config, String name) {
            return AtlantisConfig.dirOf(Atlantis.ID).toPath().resolve("bin").resolve(name + "_" + StorageTestConfigs.MOD + "_" + config.key() + ".backup");
        }

        /**
         * @return the path of the data directory in the mod directory
         */
        private static Path dir() {
            return modDir().resolve("sampledata");
        }
    }

    /**
     * Tests the write after the read at a server start, which {@code AtlantisConfig.postRegistration} runs for each
     * config: a file is written only if its bytes change.
     */
    @Nested
    @MinecraftBootstrapped
    @ExtendWith(AtlantisTestEnvironment.class)
    class StartWrites {

        private static final FileTime OLD = FileTime.fromMillis(1_000_000L);

        /**
         * Checks that a start does not write a configuration file that is up to date: its bytes and its modification
         * time stay.
         *
         * @throws Exception if the file cannot be changed or a wait fails
         */
        @Test
        void anUpToDateFileIsNotWritten() throws Exception {
            var config = StorageTestConfigs.single(new Flatfile());
            var file = modDir().resolve("sampleconfiguration.json");
            assertThat(await(config.write())).isTrue();
            var bytes = Files.readAllBytes(file);
            Files.setLastModifiedTime(file, OLD);

            start(config);

            assertThat(Files.getLastModifiedTime(file)).isEqualTo(OLD);
            assertThat(Files.readAllBytes(file)).isEqualTo(bytes);
        }

        /**
         * Checks that a start writes a file that lacks a new field once, with the field, and that the next start
         * writes nothing.
         *
         * @throws Exception if the file cannot be changed or a wait fails
         */
        @Test
        void aFileWithoutANewFieldIsWrittenOnce() throws Exception {
            var config = StorageTestConfigs.single(new Flatfile());
            var file = modDir().resolve("sampleconfiguration.json");
            Files.writeString(file, "{\"number\": 7}");
            Files.setLastModifiedTime(file, OLD);

            start(config);

            assertThat(Files.getLastModifiedTime(file)).isNotEqualTo(OLD);
            assertThat(read(file)).contains("\"number\": 7", "\"text\": \"default\"");
            var bytes = Files.readAllBytes(file);
            Files.setLastModifiedTime(file, OLD);

            start(config);

            assertThat(Files.getLastModifiedTime(file)).isEqualTo(OLD);
            assertThat(Files.readAllBytes(file)).isEqualTo(bytes);
        }

        /**
         * Checks that a start does not write an AON file that is up to date, with its comments.
         *
         * @throws Exception if the file cannot be changed or a wait fails
         */
        @Test
        void anUpToDateAonFileIsNotWritten() throws Exception {
            var config = StorageTestConfigs.aon(new Flatfile());
            var file = modDir().resolve("commented.aon");
            assertThat(await(config.write())).isTrue();
            var bytes = Files.readAllBytes(file);
            Files.setLastModifiedTime(file, OLD);

            start(config);

            assertThat(Files.getLastModifiedTime(file)).isEqualTo(OLD);
            assertThat(Files.readAllBytes(file)).isEqualTo(bytes);
        }

        /**
         * Checks that a start does not write data files that are up to date, writes a data file that lacks a field
         * once, and that the next start writes no data file.
         *
         * @throws Exception if a file cannot be changed or a wait fails
         */
        @Test
        void dataFilesAreWrittenOnlyWhenTheyChange() throws Exception {
            var config = StorageTestConfigs.data(new Flatfile());
            var current = StorageTestConfigs.newData(2);
            await(config.storage().writeSpecific(config, current));
            var currentFile = modDir().resolve("sampledata/" + current.uuid() + ".json");
            var missing = UUID.randomUUID();
            var missingFile = modDir().resolve("sampledata/" + missing + ".json");
            Files.writeString(missingFile, "{\"uuid\": \"" + missing + "\"}");
            Files.setLastModifiedTime(currentFile, OLD);
            Files.setLastModifiedTime(missingFile, OLD);

            start(config);

            assertThat(Files.getLastModifiedTime(currentFile)).isEqualTo(OLD);
            assertThat(Files.getLastModifiedTime(missingFile)).isNotEqualTo(OLD);
            assertThat(read(missingFile)).contains("\"value\": 0");
            Files.setLastModifiedTime(missingFile, OLD);

            start(config);

            assertThat(Files.getLastModifiedTime(currentFile)).isEqualTo(OLD);
            assertThat(Files.getLastModifiedTime(missingFile)).isEqualTo(OLD);
        }

        /**
         * Checks that a start does not write a configuration file that failed to read.
         *
         * @throws Exception if the file cannot be changed or a wait fails
         */
        @Test
        void aFileThatFailedToReadIsNotWritten() throws Exception {
            var config = StorageTestConfigs.single(new Flatfile());
            var file = modDir().resolve("sampleconfiguration.json");
            Files.writeString(file, "{\"number\": ");
            var bytes = Files.readAllBytes(file);
            Files.setLastModifiedTime(file, OLD);

            start(config);

            assertThat(Files.getLastModifiedTime(file)).isEqualTo(OLD);
            assertThat(Files.readAllBytes(file)).isEqualTo(bytes);
        }

        /**
         * Runs the read and the write after it, as a server start does, and waits for the writes.
         *
         * @param config the config to start
         * @throws Exception if a wait fails
         */
        private static void start(de.waterdu.atlantis.file.Config<?> config) throws Exception {
            await(config.read(true));
            await(config.writeAfterRead());
            awaitScheduledTasks();
        }
    }

    /**
     * Tests how {@link Flatfile#init} turns a path into a file or a directory.
     */
    @Nested
    @MinecraftBootstrapped
    @ExtendWith(AtlantisTestEnvironment.class)
    class InitPaths {

        /**
         * Checks that a data path with a dot is a directory, not a file.
         *
         * @throws InterruptedException if the wait for the write is interrupted
         */
        @Test
        void aDataPathWithADotIsADirectory() throws InterruptedException {
            var config = StorageTestConfigs.register(ConfigFixtures.SampleData.class, "players.v2", new Flatfile());
            var data = StorageTestConfigs.newData(1);

            assertThat(await(config.storage().writeSpecific(config, data))).isTrue();

            assertThat(modDir().resolve("players.v2")).isDirectory();
            assertThat(modDir().resolve("players.v2").resolve(data.uuid() + ".json")).exists();
        }

        /**
         * Checks that every directory of a nested data path is created.
         */
        @Test
        void aNestedDataPathIsCreated() {
            StorageTestConfigs.register(ConfigFixtures.SampleData.class, "nested/deeper/players", new Flatfile());

            assertThat(modDir().resolve("nested/deeper/players")).isDirectory();
        }

        /**
         * Checks that an AON config in a directory with a dot finds its old JSON file.
         *
         * @throws IOException if the JSON file cannot be written
         */
        @Test
        void aonMigrationWorksInADirectoryWithADot() throws IOException {
            Files.createDirectories(modDir().resolve("dir.v1"));
            Files.writeString(modDir().resolve("dir.v1/commented.json"), "{\"count\": 7}");
            var config = StorageTestConfigs.registerAon(ConfigFixtures.SampleAon.class, "dir.v1/commented.aon", new Flatfile());

            assertThat(await(config.read())).isTrue();

            assertThat(StorageTestConfigs.count(config.get())).isEqualTo(7);
        }

        /**
         * Checks that only the extension of the last path segment is removed.
         */
        @Test
        void onlyTheLastExtensionIsRemoved() {
            assertThat(Flatfile.withoutExtension("commented.aon")).isEqualTo("commented");
            assertThat(Flatfile.withoutExtension("a.b.aon")).isEqualTo("a.b");
            assertThat(Flatfile.withoutExtension("plain")).isEqualTo("plain");
            assertThat(Flatfile.withoutExtension(".hidden")).isEqualTo(".hidden");
        }
    }

    /**
     * Holds a field that Gson cannot serialize, because its adapter throws an error.
     */
    static class UnwritableData extends ConfigFixtures.SampleData {

        @JsonAdapter(ErrorAdapter.class)
        public String broken = "broken";
    }

    /**
     * Throws an error, which is not an exception, for every write and read.
     */
    static class ErrorAdapter extends TypeAdapter<String> {

        /**
         * Throws an error.
         *
         * @param out the writer
         * @param value the value
         */
        @Override
        public void write(JsonWriter out, String value) {
            throw new AssertionError("cannot write");
        }

        /**
         * Throws an error.
         *
         * @param in the reader
         * @return never returns
         */
        @Override
        public String read(JsonReader in) {
            throw new AssertionError("cannot read");
        }
    }
}
