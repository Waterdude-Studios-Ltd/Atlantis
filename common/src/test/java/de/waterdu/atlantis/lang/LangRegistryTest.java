package de.waterdu.atlantis.lang;

import com.google.gson.JsonParser;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.Message;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.testing.AddonTesting;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests how {@link LangRegistry} loads the lang file of an owner, merges it with the owner file, writes the owner file
 * and the defaults record, and saves changed texts.
 */
class LangRegistryTest {

    private static final String DEFAULTS = """
            not_a_player = "Only players can use this command!"

            [prefixes]
            prefix = "[i] "
            success = "[s] "
            warning = "[w] "

            [gym]
            doesnt_exist = "%facility% Gym does not exist!"

            [venue]
            no_data = "%facility% has no data."
            """;
    private static final String NEW_DEFAULTS = DEFAULTS
            .replace("%facility% Gym does not exist!", "%facility% Arena does not exist!")
            .replace("%facility% has no data.", "%facility% has no data yet.");
    private static final String GYM = "gym.doesnt_exist";
    private static final String VENUE = "venue.no_data";

    private String owner;
    private Path directory;

    /**
     * Starts each test with the mod loader of the test kit, and an owner ID of its own.
     *
     * @param info the test that runs
     */
    @BeforeEach
    void bootstrap(TestInfo info) {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
        this.owner = "lang_" + info.getTestMethod().orElseThrow().getName().toLowerCase();
        this.directory = Mods.modLoader().configDir().resolve(this.owner);
    }

    /**
     * Removes the texts and the files of the owner, gives the configs back and removes the mod loader of the test kit.
     *
     * @throws IOException if a file of the owner cannot be deleted
     */
    @AfterEach
    void reset() throws IOException {
        LangRegistry.clearForTesting();
        if (Files.exists(this.directory)) {
            try (Stream<Path> paths = Files.walk(this.directory)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }

        AddonTesting.clearConfigs();
        Mods.resetForTesting();
    }

    /**
     * Checks that the first load writes the owner file with the defaults, and a record of the defaults in their order.
     */
    @Test
    void firstLoadWritesTheDefaultsAndTheRecord() throws Exception {
        LangRegistry.load(this.owner, bytes(DEFAULTS));

        var defaults = LangFile.parse(DEFAULTS).entries();
        var record = JsonParser.parseString(this.read(LangFile.DEFAULTS_RECORD)).getAsJsonObject();
        assertThat(this.read(LangFile.OWNER_FILE)).isEqualTo(LangWriter.write(this.owner, defaults, defaults, Set.of()));
        assertThat(record.keySet()).containsExactlyElementsOf(defaults.keySet());
        assertThat(record.get(GYM).getAsString()).isEqualTo("%facility% Gym does not exist!");
        assertThat(this.text(GYM)).isEqualTo("%facility% Gym does not exist!");
        try (Stream<Path> files = Files.list(this.directory)) {
            assertThat(files.map(path -> path.getFileName().toString())).containsExactlyInAnyOrder(LangFile.OWNER_FILE, LangFile.DEFAULTS_RECORD);
        }
    }

    /**
     * Checks that a text of the owner file applies, and that the rewritten file has its default in a comment and every
     * other text.
     */
    @Test
    void ownerEditApplies() throws IOException {
        this.write(LangFile.OWNER_FILE, "[gym]\ndoesnt_exist = \"x\"\n");

        LangRegistry.load(this.owner, bytes(DEFAULTS));

        var file = this.read(LangFile.OWNER_FILE);
        assertThat(this.text(GYM)).isEqualTo("x");
        assertThat(this.text(VENUE)).isEqualTo("%facility% has no data.");
        assertThat(file).contains("# Default: \"%facility% Gym does not exist!\"\ndoesnt_exist = \"x\"");
        assertThat(file).contains("no_data = \"%facility% has no data.\"");
    }

    /**
     * Checks that a new default replaces a text that the owner did not change, and that a changed text stays.
     */
    @Test
    void newDefaultReplacesAnUnchangedText() throws IOException {
        LangRegistry.load(this.owner, bytes(DEFAULTS));
        this.write(LangFile.OWNER_FILE, this.read(LangFile.OWNER_FILE).replace("\"%facility% has no data.\"", "\"mine\""));

        LangRegistry.load(this.owner, bytes(NEW_DEFAULTS));

        assertThat(this.text(GYM)).isEqualTo("%facility% Arena does not exist!");
        assertThat(this.text(VENUE)).isEqualTo("mine");
        assertThat(this.read(LangFile.OWNER_FILE)).contains("# Default: \"%facility% has no data yet.\"\nno_data = \"mine\"");
    }

    /**
     * Checks that the old {@code lang.json} is not read or changed, and that one info line tells about it on the first
     * load only.
     */
    @Test
    void oldJsonFileIsLeftAlone() throws IOException {
        var old = "{\"gym.doesnt_exist\": \"edited\"}";
        this.write(LangFile.OLD_OWNER_FILE, old);

        try (var log = LogCapture.atlantis()) {
            LangRegistry.load(this.owner, bytes(DEFAULTS));
            Files.delete(this.directory.resolve(LangFile.OWNER_FILE));
            LangRegistry.reload(this.owner);

            assertThat(messages(log.events(Level.INFO)).stream().filter(message -> message.contains(LangFile.OLD_OWNER_FILE))).hasSize(1);
        }

        assertThat(this.text(GYM)).isEqualTo("%facility% Gym does not exist!");
        assertThat(this.read(LangFile.OLD_OWNER_FILE)).isEqualTo(old);
    }

    /**
     * Checks that an owner file with a duplicate key keeps the last good texts, is not rewritten and logs the line.
     */
    @Test
    void brokenOwnerFileKeepsTheLastGoodMap() throws IOException {
        LangRegistry.load(this.owner, bytes(DEFAULTS));
        this.write(LangFile.OWNER_FILE, "[gym]\ndoesnt_exist = \"x\"\n");
        assertThat(LangRegistry.reload(this.owner)).isTrue();

        var broken = "a = \"x\"\na = \"y\"\n";
        this.write(LangFile.OWNER_FILE, broken);
        try (var log = LogCapture.atlantis()) {
            assertThat(LangRegistry.reload(this.owner)).isFalse();
            assertThat(messages(log.events(Level.ERROR))).singleElement().asString().contains(LangFile.OWNER_FILE, "line 2");
        }

        assertThat(this.text(GYM)).isEqualTo("x");
        assertThat(this.read(LangFile.OWNER_FILE)).isEqualTo(broken);
    }

    /**
     * Checks that a broken owner file on the first load gives the defaults and is not rewritten.
     */
    @Test
    void brokenOwnerFileOnTheFirstLoadGivesTheDefaults() throws IOException {
        var broken = "[gym\n";
        this.write(LangFile.OWNER_FILE, broken);

        LangRegistry.load(this.owner, bytes(DEFAULTS));

        assertThat(this.text(GYM)).isEqualTo("%facility% Gym does not exist!");
        assertThat(this.read(LangFile.OWNER_FILE)).isEqualTo(broken);
        assertThat(this.directory.resolve(LangFile.DEFAULTS_RECORD)).doesNotExist();
    }

    /**
     * Checks that a save after a failed read of the owner file logs an error and does not write, while a set still
     * applies, and that a reload of the fixed file lets a save write again.
     */
    @Test
    void saveRefusesUntilABrokenFileIsReadAgain() throws IOException {
        var broken = "[gym\n";
        this.write(LangFile.OWNER_FILE, broken);
        LangRegistry.load(this.owner, bytes(DEFAULTS));

        LangRegistry.set(this.owner, VENUE, Message.of("mine"));
        try (var log = LogCapture.atlantis()) {
            assertThat(LangRegistry.save(this.owner)).isFalse();
            assertThat(messages(log.events(Level.ERROR))).singleElement().asString().contains(LangFile.OWNER_FILE, this.owner);
        }

        assertThat(this.text(VENUE)).isEqualTo("mine");
        assertThat(this.read(LangFile.OWNER_FILE)).isEqualTo(broken);
        assertThat(this.directory.resolve(LangFile.DEFAULTS_RECORD)).doesNotExist();

        this.write(LangFile.OWNER_FILE, "[gym]\ndoesnt_exist = \"x\"\n");
        assertThat(LangRegistry.reload(this.owner)).isTrue();
        LangRegistry.set(this.owner, VENUE, Message.of("mine"));

        assertThat(LangRegistry.save(this.owner)).isTrue();
        assertThat(this.read(LangFile.OWNER_FILE)).contains("doesnt_exist = \"x\"", "no_data = \"mine\"");
        assertThat(this.directory.resolve(LangFile.DEFAULTS_RECORD)).exists();
    }

    /**
     * Checks that a load of new defaults with a broken owner file keeps the old texts and refuses a save, so that old
     * texts are never written as changes against the new defaults.
     */
    @Test
    void newDefaultsWithABrokenFileRefuseASave() throws IOException {
        LangRegistry.load(this.owner, bytes(DEFAULTS));
        var broken = "a = \"x\"\na = \"y\"\n";
        this.write(LangFile.OWNER_FILE, broken);

        LangRegistry.load(this.owner, bytes(NEW_DEFAULTS));

        assertThat(this.text(GYM)).isEqualTo("%facility% Gym does not exist!");
        assertThat(LangRegistry.save(this.owner)).isFalse();
        assertThat(this.read(LangFile.OWNER_FILE)).isEqualTo(broken);
        assertThat(JsonParser.parseString(this.read(LangFile.DEFAULTS_RECORD)).getAsJsonObject().get(GYM).getAsString()).isEqualTo("%facility% Gym does not exist!");
    }

    /**
     * Checks that an owner value of the wrong type is dropped with an info line and gets its default, and that the
     * rest of the file applies.
     */
    @Test
    void wrongTypesAreDroppedAndTheRestApplies() throws IOException {
        this.write(LangFile.OWNER_FILE, "[gym]\ndoesnt_exist = 5\n\n[venue]\nno_data = \"mine\"\n");

        try (var log = LogCapture.atlantis()) {
            LangRegistry.load(this.owner, bytes(DEFAULTS));

            assertThat(messages(log.events(Level.INFO))).anySatisfy(message -> assertThat(message).contains(GYM, "a number"));
        }

        assertThat(this.text(GYM)).isEqualTo("%facility% Gym does not exist!");
        assertThat(this.text(VENUE)).isEqualTo("mine");
        assertThat(this.read(LangFile.OWNER_FILE)).contains("doesnt_exist = \"%facility% Gym does not exist!\"");
    }

    /**
     * Checks that an owner key without a default is logged at info level and removed from the file, and that an extra
     * placeholder is logged as a warning.
     */
    @Test
    void unknownKeysAndExtraPlaceholdersAreLogged() throws IOException {
        this.write(LangFile.OWNER_FILE, "gone = \"x\"\n\n[venue]\nno_data = \"%other%\"\n");

        try (var log = LogCapture.atlantis()) {
            LangRegistry.load(this.owner, bytes(DEFAULTS));

            assertThat(messages(log.events(Level.INFO))).anySatisfy(message -> assertThat(message).contains("gone"));
            assertThat(messages(log.events(Level.WARN))).singleElement().asString().contains(VENUE, "%other%");
        }

        assertThat(this.read(LangFile.OWNER_FILE)).doesNotContain("gone");
    }

    /**
     * Checks that a malformed record logs a warning, and that the merge then counts only texts that are the same as
     * their new default as not changed.
     */
    @Test
    void malformedRecordIsIgnored() throws IOException {
        this.write(LangFile.OWNER_FILE, "[gym]\ndoesnt_exist = \"x\"\n");
        this.write(LangFile.DEFAULTS_RECORD, "{\"gym.doesnt_exist\": {}}");

        try (var log = LogCapture.atlantis()) {
            LangRegistry.load(this.owner, bytes(DEFAULTS));

            assertThat(messages(log.events(Level.WARN))).singleElement().asString().contains(LangFile.DEFAULTS_RECORD);
        }

        assertThat(this.text(GYM)).isEqualTo("x");
        assertThat(JsonParser.parseString(this.read(LangFile.DEFAULTS_RECORD)).getAsJsonObject().get(GYM).getAsString()).isEqualTo("%facility% Gym does not exist!");
    }

    /**
     * Checks that a lang file that is not valid TOML logs an error and leaves the owner out.
     */
    @Test
    void brokenDefaultsLeaveTheOwnerOut() {
        try (var log = LogCapture.atlantis()) {
            LangRegistry.load(this.owner, bytes("[gym\n"));

            assertThat(messages(log.events(Level.ERROR))).singleElement().asString().contains(this.owner);
        }

        assertThat(LangRegistry.countOwnedBy(this.owner)).isZero();
        assertThat(LangRegistry.reload(this.owner)).isFalse();
        assertThat(this.directory).doesNotExist();
    }

    /**
     * Checks that a set text applies at once, and that a save writes it to the owner file with its default.
     */
    @Test
    void setAndSaveWriteTheOwnerFile() throws IOException {
        LangRegistry.load(this.owner, bytes(DEFAULTS));
        var mine = Message.of("mine");

        LangRegistry.set(this.owner, VENUE, mine);
        mine.update(Message.of("changed after set"));

        assertThat(this.text(VENUE)).isEqualTo("mine");
        assertThat(LangRegistry.save(this.owner)).isTrue();
        assertThat(this.read(LangFile.OWNER_FILE)).contains("# Default: \"%facility% has no data.\"\nno_data = \"mine\"");
        assertThat(LangRegistry.reload(this.owner)).isTrue();
        assertThat(this.text(VENUE)).isEqualTo("mine");
    }

    /**
     * Checks that a set for an unknown owner or path throws, and that a save of an unknown owner fails.
     */
    @Test
    void setAndSaveRefuseUnknownOwnersAndPaths() {
        LangRegistry.load(this.owner, bytes(DEFAULTS));

        assertThatThrownBy(() -> LangRegistry.set(this.owner, "gym.unknown", Message.of("x"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LangRegistry.set("lang_nobody", GYM, Message.of("x"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(LangRegistry.save("lang_nobody")).isFalse();
        assertThat(LangRegistry.reload("lang_nobody")).isFalse();
    }

    /**
     * Checks that the entries come in the order of the defaults as copies, so that a change to one does not change the
     * registry.
     */
    @Test
    void entriesAreCopiesInDefaultsOrder() {
        LangRegistry.load(this.owner, bytes(DEFAULTS));

        var entries = LangRegistry.entries(this.owner);
        entries.get(GYM).update(Message.of("changed"));

        assertThat(entries.keySet()).containsExactly("not_a_player", LangFile.PREFIX, LangFile.SUCCESS, LangFile.WARNING, GYM, VENUE);
        assertThat(this.text(GYM)).isEqualTo("%facility% Gym does not exist!");
        assertThat(LangRegistry.entries("lang_nobody")).isEmpty();
    }

    /**
     * Checks that a remove drops the texts and the defaults of the owner.
     */
    @Test
    void removeDropsTheTextsAndTheDefaults() {
        LangRegistry.load(this.owner, bytes(DEFAULTS));

        assertThat(LangRegistry.remove(this.owner)).isEqualTo(6);
        assertThat(LangRegistry.message(this.owner, GYM)).isNull();
        assertThat(LangRegistry.entries(this.owner)).isEmpty();
        assertThat(LangRegistry.reload(this.owner)).isFalse();
    }

    /**
     * Checks that a reload of every config fails while the owner file is broken, names the owner file in the read
     * failures, and succeeds again after the file is fixed.
     *
     * @throws Exception if a file cannot be written or the reload does not complete
     */
    @Test
    void aFullReloadFailsWhileTheOwnerFileIsBroken() throws Exception {
        LangRegistry.load(this.owner, bytes(DEFAULTS));
        this.write(LangFile.OWNER_FILE, "a = \"x\"\na = \"y\"\n");

        assertThat(await(AtlantisConfig.reload(this.owner, List.of()))).isFalse();
        assertThat(AtlantisConfig.readFailures(this.owner)).containsOnlyKeys(LangFile.OWNER_FILE);
        assertThat(AtlantisConfig.readFailures(this.owner).get(LangFile.OWNER_FILE)).contains("line 2");

        this.write(LangFile.OWNER_FILE, "[gym]\ndoesnt_exist = \"x\"\n");

        assertThat(await(AtlantisConfig.reload(this.owner, List.of()))).isTrue();
        assertThat(AtlantisConfig.readFailures(this.owner)).isEmpty();
        assertThat(this.text(GYM)).isEqualTo("x");
    }

    /**
     * Checks that a reload of every config of a mod without a lang file is successful.
     *
     * @throws Exception if the reload does not complete
     */
    @Test
    void aFullReloadWithoutLangIsSuccessful() throws Exception {
        assertThat(await(AtlantisConfig.reload(this.owner, List.of()))).isTrue();
        assertThat(AtlantisConfig.readFailures(this.owner)).isEmpty();
    }

    /**
     * Checks that an owner file that is not UTF-8 is logged and reported as such.
     *
     * @throws IOException if the file cannot be written
     */
    @Test
    void anOwnerFileThatIsNotUtf8IsReported() throws IOException {
        LangRegistry.load(this.owner, bytes(DEFAULTS));
        Files.write(this.directory.resolve(LangFile.OWNER_FILE), "[gym]\ndoesnt_exist = \"é\"\n".getBytes(StandardCharsets.UTF_16));

        try (var log = LogCapture.atlantis()) {
            assertThat(LangRegistry.reload(this.owner)).isFalse();
            assertThat(messages(log.events(Level.ERROR))).singleElement().asString().contains("not valid UTF-8");
        }

        assertThat(LangRegistry.readError(this.owner)).contains("not valid UTF-8");
    }

    /**
     * Waits for a future of a reload.
     *
     * @param future the future
     * @param <T> the type of the result
     * @return the result
     * @throws Exception if the future fails or does not complete in 10 seconds
     */
    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(60, TimeUnit.SECONDS);
    }

    /**
     * Checks that a load that changes no text leaves the files alone, and that no temporary file stays.
     */
    @Test
    void anUnchangedFileIsNotWrittenAgain() throws IOException {
        LangRegistry.load(this.owner, bytes(DEFAULTS));
        var old = FileTime.fromMillis(1_000_000);
        for (var name : List.of(LangFile.OWNER_FILE, LangFile.DEFAULTS_RECORD)) {
            Files.setLastModifiedTime(this.directory.resolve(name), old);
        }

        LangRegistry.load(this.owner, bytes(DEFAULTS));

        try (var files = Files.list(this.directory)) {
            assertThat(files).hasSize(2).allSatisfy(file -> assertThat(Files.getLastModifiedTime(file)).isEqualTo(old));
        }
    }

    /**
     * Checks that a load deletes the temporary files of both files that are older than a day, and no other file.
     */
    @Test
    void oldTemporaryFilesAreDeleted() throws IOException {
        var old = FileTime.from(Instant.now().minus(Duration.ofHours(25)));
        for (var name : List.of("lang.toml.1.tmp", ".lang.defaults.json.1.tmp", "other.toml.1.tmp")) {
            this.write(name, "old");
            Files.setLastModifiedTime(this.directory.resolve(name), old);
        }

        this.write("lang.toml.2.tmp", "recent");

        LangRegistry.load(this.owner, bytes(DEFAULTS));

        try (var files = Files.list(this.directory)) {
            assertThat(files.map(path -> path.getFileName().toString())).containsExactlyInAnyOrder(LangFile.OWNER_FILE, LangFile.DEFAULTS_RECORD, "other.toml.1.tmp", "lang.toml.2.tmp");
        }
    }

    /**
     * Checks that a directory whose files cannot be reached counts as a file that failed to read, not as a missing one.
     */
    @Test
    void aFileThatCannotBeReachedIsNotMissing() throws IOException {
        this.write(LangFile.OWNER_FILE, "[venue]\nno_data = \"mine\"");
        assumeTrue(this.directory.toFile().setExecutable(false, false) && !Files.isExecutable(this.directory));

        try {
            LangRegistry.load(this.owner, bytes(DEFAULTS));

            assertThat(LangRegistry.readError(this.owner)).contains("AccessDenied");
        } finally {
            this.directory.toFile().setExecutable(true);
        }
    }

    /**
     * Gets the loaded text of a path of the owner of the test.
     *
     * @param path the path of the text
     * @return the text, or {@code null} if there is none
     */
    private String text(String path) {
        var message = LangRegistry.message(this.owner, path);
        return message == null ? null : message.text();
    }

    /**
     * Reads a file of the owner directory.
     *
     * @param name the file name
     * @return the content of the file
     * @throws IOException if the file cannot be read
     */
    private String read(String name) throws IOException {
        return Files.readString(this.directory.resolve(name), StandardCharsets.UTF_8);
    }

    /**
     * Writes a file to the owner directory, and makes the directory if it does not exist.
     *
     * @param name the file name
     * @param content the content of the file
     * @throws IOException if the file cannot be written
     */
    private void write(String name, String content) throws IOException {
        Files.createDirectories(this.directory);
        Files.writeString(this.directory.resolve(name), content, StandardCharsets.UTF_8);
    }

    /**
     * Encodes a lang file as UTF-8.
     *
     * @param toml the content of the file
     * @return the bytes
     */
    private static byte[] bytes(String toml) {
        return toml.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Gets the formatted messages of log events.
     *
     * @param events the events
     * @return the messages, in the order of the events
     */
    private static List<String> messages(List<LogEvent> events) {
        return events.stream().map(event -> event.getMessage().getFormattedMessage()).toList();
    }
}
