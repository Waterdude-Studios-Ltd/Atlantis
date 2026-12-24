package de.waterdu.atlantis.trident.addon;

import de.waterdu.atlantis.trident.TridentTest;
import de.waterdu.atlantis.trident.reload.AddonDiff;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests that {@link AddonSource} reads jars into memory and directories from disk.
 */
public class AddonSourceTest {

    private static final byte[] MAIN = {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE, 1};
    private static final byte[] MAIN_V2 = {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE, 2};

    /**
     * Checks that a jar source keeps its entries after the jar changes, lists its classes without
     * {@code META-INF} entries, and serves its entries through URLs.
     *
     * @param directory a temporary directory
     */
    @Test
    void readsJarIntoMemory(@TempDir Path directory) throws IOException {
        var jar = TridentTest.jar(directory, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, Map.of("a/Main.class", MAIN, "META-INF/versions/9/a/Main.class", MAIN));
        var source = AddonSource.of(List.of(jar), 1);
        TridentTest.jar(directory, "a.jar", null, Map.of("a/Main.class", MAIN_V2));

        assertThat(source.isLive()).isFalse();
        assertThat(source.generation()).isEqualTo(1);
        assertThat(source.paths()).containsExactly(jar);
        assertThat(source.entries()).containsExactly("META-INF/versions/9/a/Main.class", "a/Main.class", AddonMetadata.FILE_NAME);
        assertThat(source.classNames()).containsExactly("a.Main");
        assertThat(source.classBytes("a.Main")).isEqualTo(MAIN);
        assertThat(source.read("/a/Main.class")).isEqualTo(MAIN);
        assertThat(source.read("missing")).isNull();
        assertThat(source.origin("a/Main.class")).isEqualTo(jar);
        assertThat(source.classHashes()).containsExactly(Map.entry("a.Main", AddonDiff.hash(MAIN)));
        assertThat(source.snapshot()).isSameAs(source);

        var url = Objects.requireNonNull(source.url(AddonMetadata.FILE_NAME));
        assertThat(url.getProtocol()).isEqualTo(AddonSource.SCHEME);

        try (InputStream input = url.openStream()) {
            assertThat(new String(input.readAllBytes(), StandardCharsets.UTF_8)).contains("\"id\": \"a\"");
        }

        assertThat(source.urls("a/Main.class")).hasSize(1);
        assertThat(source.url("missing")).isNull();
    }

    /**
     * Checks that a directory source reads changed files from disk, and that its snapshot does not change.
     *
     * @param directory a temporary directory
     */
    @Test
    void readsDirectoryOnEachLookup(@TempDir Path directory) throws IOException {
        var classes = Files.createDirectories(directory.resolve("classes"));
        var resources = Files.createDirectories(directory.resolve("resources"));
        Files.createDirectories(classes.resolve("a"));
        Files.write(classes.resolve("a/Main.class"), MAIN);
        Files.writeString(resources.resolve(AddonMetadata.FILE_NAME), "{}");
        var source = AddonSource.of(List.of(classes, resources), 1);
        var snapshot = source.snapshot();

        Files.write(classes.resolve("a/Main.class"), MAIN_V2);
        Files.write(classes.resolve("a/Extra.class"), MAIN);

        assertThat(source.isLive()).isTrue();
        assertThat(source.classNames()).containsExactly("a.Extra", "a.Main");
        assertThat(source.classBytes("a.Main")).isEqualTo(MAIN_V2);
        assertThat(source.origin(AddonMetadata.FILE_NAME)).isEqualTo(resources);
        assertThat(source.url("a/Main.class")).isEqualTo(classes.resolve("a/Main.class").toUri().toURL());
        assertThat(snapshot.isLive()).isFalse();
        assertThat(snapshot.classNames()).containsExactly("a.Main");
        assertThat(snapshot.classBytes("a.Main")).isEqualTo(MAIN);
    }

    /**
     * Checks that a new generation keeps the previous one as it was when it became current, without the generation
     * before it.
     *
     * @param directory a temporary directory
     */
    @Test
    void keepsPreviousGeneration(@TempDir Path directory) throws IOException {
        var classes = Files.createDirectories(directory.resolve("classes"));
        Files.write(classes.resolve("Main.class"), MAIN);
        var first = AddonSource.of(List.of(classes), 1);
        var second = AddonSource.of(List.of(classes), 1).withGeneration(2, first);
        Files.write(classes.resolve("Main.class"), MAIN_V2);
        var third = AddonSource.ofEntries(directory, Map.of("Main.class", MAIN), 1).withGeneration(3, second);

        assertThat(second.generation()).isEqualTo(2);
        assertThat(second.previous()).isNotNull().satisfies(previous -> {
            assertThat(previous.generation()).isEqualTo(1);
            assertThat(previous.classBytes("Main")).isEqualTo(MAIN);
        });
        assertThat(third.previous()).isNotNull().satisfies(previous -> {
            assertThat(previous.generation()).isEqualTo(2);
            assertThat(previous.isLive()).isFalse();
            assertThat(previous.classBytes("Main")).isEqualTo(MAIN);
            assertThat(previous.previous()).isNull();
        });
    }

    /**
     * Checks that excluded classes are absent from every read of a directory source, also under a generation name,
     * from its snapshot, from a new generation and from a directory that it writes, while other entries stay.
     *
     * @param directory a temporary directory
     */
    @Test
    void excludedClassesAreAbsentFromEveryRead(@TempDir Path directory) throws IOException {
        var classes = Files.createDirectories(directory.resolve("classes"));
        Files.createDirectories(classes.resolve("a/client"));
        Files.write(classes.resolve("a/Main.class"), MAIN);
        Files.write(classes.resolve("a/client/Screen.class"), MAIN);
        Files.write(classes.resolve("a/client/Screen$Part.class"), MAIN);
        var source = AddonSource.of(List.of(classes), 1, List.of("a.client.Screen", "a.client.Screen$Part"));

        for (var view : List.of(source, source.snapshot(), source.withGeneration(2, source))) {
            assertThat(view.entries()).containsExactly("a/Main.class");
            assertThat(view.classNames()).containsExactly("a.Main");
            assertThat(view.classBytes()).containsOnlyKeys("a.Main");
            assertThat(view.classBytes("a.client.Screen")).isNull();
            assertThat(view.read("a/client/Screen.class@2")).isNull();
            assertThat(view.url("a/client/Screen.class")).isNull();
            assertThat(view.urls("a/client/Screen$Part.class")).isEmpty();
            assertThat(view.origin("a/client/Screen.class")).isNull();
            assertThat(view.classBytes("a.Main")).isEqualTo(MAIN);
        }

        assertThat(source.withGeneration(2, source).previous()).isNotNull().satisfies(previous -> assertThat(previous.classNames()).containsExactly("a.Main"));

        var target = directory.resolve("live");
        source.syncTo(target);
        assertThat(target.resolve("a/Main.class")).exists();
        assertThat(target.resolve("a/client")).doesNotExist();
    }

    /**
     * Checks that {@link AddonSource#removeClasses(Path, java.util.Collection)} writes a jar again without the
     * classes, keeps the other entries, and that a class list is read one name on each line.
     *
     * @param directory a temporary directory
     */
    @Test
    void removesClassesFromAJar(@TempDir Path directory) throws IOException {
        var jar = TridentTest.jar(directory, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, Map.of("a/Main.class", MAIN, "a/client/Screen.class", MAIN_V2, AddonSource.CLIENT_CLASSES, " a.client.Screen \r\n\n".getBytes(StandardCharsets.UTF_8)));
        var listed = AddonSource.parseClassList(Objects.requireNonNull(AddonSource.of(List.of(jar), 1).read(AddonSource.CLIENT_CLASSES)));

        AddonSource.removeClasses(jar, listed);

        var source = AddonSource.of(List.of(jar), 1);
        assertThat(listed).containsExactly("a.client.Screen");
        assertThat(source.entries()).containsExactly(AddonSource.CLIENT_CLASSES, "a/Main.class", AddonMetadata.FILE_NAME);
        assertThat(source.classBytes("a.Main")).isEqualTo(MAIN);
        assertThat(directory).isDirectoryNotContaining(path -> path.getFileName().toString().endsWith(".tmp"));
    }

    /**
     * Checks that {@link AddonSource#syncTo(Path)} writes new and changed entries and deletes removed ones.
     *
     * @param directory a temporary directory
     */
    @Test
    void syncsToDirectory(@TempDir Path directory) throws IOException {
        var target = directory.resolve("live");
        AddonSource.ofEntries(directory, Map.of("a/Main.class", MAIN, "a/old/Old.class", MAIN), 1).syncTo(target);
        assertThat(target.resolve("a/old/Old.class")).exists();

        AddonSource.ofEntries(directory, Map.of("a/Main.class", MAIN_V2, "addon.json", new byte[0]), 2).syncTo(target);

        assertThat(target.resolve("a/Main.class")).hasBinaryContent(MAIN_V2);
        assertThat(target.resolve("addon.json")).exists();
        assertThat(target.resolve("a/old")).doesNotExist();
    }

    /**
     * Checks that a jar with an entry that leaves the jar folder is refused.
     *
     * @param directory a temporary directory
     * @throws IOException if the jar cannot be written
     */
    @Test
    void aJarEntryThatLeavesTheFolderIsRefused(@TempDir Path directory) throws IOException {
        var jar = TridentTest.jar(directory, "evil.jar", """
                {"id": "evil", "version": "1.0.0"}
                """, Map.of("../../mods/x.jar", MAIN));

        assertThatThrownBy(() -> AddonSource.of(List.of(jar), 1)).isInstanceOf(UncheckedIOException.class);
    }

    /**
     * Checks that a sync refuses an entry that would leave the target folder, and writes nothing there.
     *
     * @param directory a temporary directory
     */
    @Test
    void aSyncRefusesEntriesThatLeaveTheFolder(@TempDir Path directory) {
        var target = directory.resolve("live");
        var source = AddonSource.ofEntries(directory, Map.of("../outside.class", MAIN), 1);

        assertThatThrownBy(() -> source.syncTo(target)).isInstanceOf(UncheckedIOException.class);
        assertThat(directory.resolve("outside.class")).doesNotExist();
    }

    /**
     * Checks which entry names can be paths inside a folder.
     */
    @Test
    void onlyRelativeEntryNamesAreSafe() {
        assertThat(AddonSource.isSafeEntry("a/Main.class")).isTrue();
        assertThat(AddonSource.isSafeEntry("../x")).isFalse();
        assertThat(AddonSource.isSafeEntry("a/../../x")).isFalse();
        assertThat(AddonSource.isSafeEntry("/abs/x")).isFalse();
        assertThat(AddonSource.isSafeEntry("a//b")).isFalse();
        assertThat(AddonSource.isSafeEntry("a\\b")).isFalse();
        assertThat(AddonSource.isSafeEntry("C:/x")).isFalse();
    }

    /**
     * Checks that entries whose names differ only in case are refused on a file system that ignores case, and are
     * written as two files on one that does not.
     *
     * @param directory a temporary directory
     * @throws IOException if the probe file cannot be written
     */
    @Test
    void entriesThatDifferOnlyInCaseNeedACaseSensitiveFileSystem(@TempDir Path directory) throws IOException {
        var target = directory.resolve("live");
        var source = AddonSource.ofEntries(directory, Map.of("a/A.class", MAIN, "a/a.class", MAIN_V2), 1);
        var probe = Files.createFile(directory.resolve("Probe"));
        var ignoresCase = Files.exists(directory.resolve("probe"));
        Files.delete(probe);

        if (ignoresCase) {
            assertThatThrownBy(() -> source.syncTo(target)).isInstanceOf(UncheckedIOException.class).hasStackTraceContaining("ignores case");
        } else {
            source.syncTo(target);
            assertThat(target.resolve("a/A.class")).hasBinaryContent(MAIN);
            assertThat(target.resolve("a/a.class")).hasBinaryContent(MAIN_V2);
        }
    }

    /**
     * Checks that the entries under a prefix are read, and that other entries are not.
     *
     * @param directory a temporary directory
     */
    @Test
    void readsEntriesUnderAPrefix(@TempDir Path directory) {
        var source = AddonSource.ofEntries(directory, Map.of("data/a/one.json", MAIN, "data/a/two.json", MAIN_V2, "data/b/three.json", MAIN), 1);

        assertThat(source.entriesUnder("data/a/")).containsOnlyKeys("data/a/one.json", "data/a/two.json");
    }

    /**
     * Checks that a class list that starts with a UTF-8 byte order mark gives the first name without it.
     */
    @Test
    void aClassListLosesItsByteOrderMark() {
        var bytes = "\uFEFFa.client.Screen\na.client.Screen$Part\n".getBytes(StandardCharsets.UTF_8);

        assertThat(AddonSource.parseClassList(bytes)).containsExactly("a.client.Screen", "a.client.Screen$Part");
    }

    /**
     * Checks that a class list refuses a line that is not a binary class name, such as a glob, a path or a name with
     * an empty part, and names the line. The names of package infos and of Kotlin classes stay valid.
     */
    @Test
    void aClassListRefusesALineThatIsNotABinaryClassName() {
        for (var line : List.of("a.client.*", "a/client/Screen", "a..Screen", ".Screen", "a.Screen.", "a.client Screen", "a.Scr;een")) {
            assertThatThrownBy(() -> AddonSource.parseClassList(("a.Main\n" + line + "\n").getBytes(StandardCharsets.UTF_8)))
                    .as(line)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Line 2 is not a binary class name: \"" + line + "\"");
        }

        assertThat(AddonSource.parseClassList("a.package-info\na.HudKt$draw$1\n_a.$Hud\n".getBytes(StandardCharsets.UTF_8)))
                .containsExactly("a.package-info", "a.HudKt$draw$1", "_a.$Hud");
    }
}
