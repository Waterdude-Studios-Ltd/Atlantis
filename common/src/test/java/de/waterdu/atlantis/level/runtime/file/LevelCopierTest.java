package de.waterdu.atlantis.level.runtime.file;

import de.waterdu.atlantis.level.runtime.RuntimeLevelException;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link LevelCopier}.
 */
@MinecraftBootstrapped
class LevelCopierTest {

    private static final LevelCopier.Limits LIMITS = new LevelCopier.Limits(1000, 1_000_000);

    /**
     * Writes a zip file with the given entries. An entry whose content is {@code null} is a directory.
     *
     * @param file the zip file
     * @param entries the entry names and contents, in order
     * @throws IOException if the file cannot be written
     */
    private static void zip(Path file, Map<String, String> entries) throws IOException {
        try (var out = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));

                if (entry.getValue() != null) {
                    out.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                }

                out.closeEntry();
            }
        }
    }

    /**
     * Creates the tag of a chunk with one section of stone at each given section Y and one section of air.
     *
     * @param dataVersion the data version of the chunk
     * @param stoneSections the section Ys with stone
     * @return the chunk tag
     */
    private static CompoundTag chunk(int dataVersion, int... stoneSections) {
        var tag = new CompoundTag();
        tag.putInt("DataVersion", dataVersion);
        tag.putString("Status", "minecraft:full");
        var sections = new ListTag();
        for (var y : stoneSections) {
            sections.add(section(y, "minecraft:stone"));
        }

        sections.add(section(30, "minecraft:air"));
        tag.put("sections", sections);

        return tag;
    }

    /**
     * Creates the tag of a section with one block in its palette.
     *
     * @param y the section Y
     * @param block the block id
     * @return the section tag
     */
    private static CompoundTag section(int y, String block) {
        var section = new CompoundTag();
        section.putByte("Y", (byte) y);
        var state = new CompoundTag();
        state.put("Name", StringTag.valueOf(block));
        var palette = new ListTag();
        palette.add(state);
        var states = new CompoundTag();
        states.put("palette", palette);
        section.put("block_states", states);

        return section;
    }

    /**
     * Writes a chunk into the region folder of a dimension folder.
     *
     * @param dimension the dimension folder
     * @param tag the chunk tag
     * @throws IOException if the region file cannot be written
     */
    private static void writeChunk(Path dimension, CompoundTag tag) throws IOException {
        var region = dimension.resolve("region");
        Files.createDirectories(region);

        try (var file = new RegionFile(new RegionStorageInfo("test", Level.OVERWORLD, "chunk"), region.resolve("r.0.0.mca"), region, false);
             var out = file.getChunkDataOutputStream(new ChunkPos(0, 0))) {
            NbtIo.write(tag, out);
        }
    }

    /**
     * Gets the data version of the running game.
     *
     * @return the data version
     */
    private static int current() {
        return SharedConstants.getCurrentVersion().getDataVersion().getVersion();
    }

    /**
     * Checks that safe names pass and lose their trailing slash.
     *
     * @throws RuntimeLevelException never
     */
    @Test
    void safeNamesPass() throws RuntimeLevelException {
        assertThat(LevelCopier.normalize("region/r.0.0.mca")).isEqualTo("region/r.0.0.mca");
        assertThat(LevelCopier.normalize("world/DIM-1/region/")).isEqualTo("world/DIM-1/region");
    }

    /**
     * Checks that names that could leave the target folder, or that are not plain, are refused.
     */
    @Test
    void unsafeNamesAreRefused() {
        for (var name : List.of("../evil", "region/../../evil", "/etc/passwd", "C:/evil", "region\\..\\evil", "region//r.0.0.mca", "./region", "region/.", "", "a\u0000b")) {
            assertThatThrownBy(() -> LevelCopier.normalize(name)).as(name).isInstanceOf(RuntimeLevelException.class);
        }
    }

    /**
     * Checks the layouts of dimension folders, at the root and in one top-level folder.
     *
     * @throws RuntimeLevelException never
     */
    @Test
    void dimensionFolderLayouts() throws RuntimeLevelException {
        assertThat(LevelCopier.detectLayout(List.of("region/r.0.0.mca", "entities/r.0.0.mca"), null)).isEqualTo(new LevelCopier.Layout(false, ""));
        assertThat(LevelCopier.detectLayout(List.of("arena", "arena/region", "arena/region/r.0.0.mca"), null)).isEqualTo(new LevelCopier.Layout(false, "arena/"));
    }

    /**
     * Checks the layouts of world saves for the overworld, the nether, the end and a custom dimension.
     *
     * @throws RuntimeLevelException never
     */
    @Test
    void worldSaveLayouts() throws RuntimeLevelException {
        var names = List.of("world/level.dat", "world/region/r.0.0.mca", "world/DIM-1/region/r.0.0.mca", "world/DIM1/region/r.0.0.mca", "world/dimensions/test/arena/region/r.0.0.mca");

        assertThat(LevelCopier.detectLayout(names, null)).isEqualTo(new LevelCopier.Layout(true, "world/"));
        assertThat(LevelCopier.detectLayout(names, "minecraft:the_nether")).isEqualTo(new LevelCopier.Layout(true, "world/DIM-1/"));
        assertThat(LevelCopier.detectLayout(names, "minecraft:the_end")).isEqualTo(new LevelCopier.Layout(true, "world/DIM1/"));
        assertThat(LevelCopier.detectLayout(names, "test:arena")).isEqualTo(new LevelCopier.Layout(true, "world/dimensions/test/arena/"));
        assertThat(LevelCopier.detectLayout(List.of("level.dat", "region/r.0.0.mca"), null)).isEqualTo(new LevelCopier.Layout(true, ""));
    }

    /**
     * Checks that archives without a usable layout, or with more than one candidate, are refused.
     */
    @Test
    void unclearLayoutsAreRefused() {
        assertThatThrownBy(() -> LevelCopier.detectLayout(List.of("readme.txt"), null)).isInstanceOf(RuntimeLevelException.class);
        assertThatThrownBy(() -> LevelCopier.detectLayout(List.of("a/region/r.0.0.mca", "b/region/r.0.0.mca"), null)).isInstanceOf(RuntimeLevelException.class);
        assertThatThrownBy(() -> LevelCopier.detectLayout(List.of("a/level.dat", "b/level.dat", "a/region/r.0.0.mca"), null)).isInstanceOf(RuntimeLevelException.class);
        assertThatThrownBy(() -> LevelCopier.detectLayout(List.of("world/level.dat", "world/region/r.0.0.mca"), "minecraft:the_nether")).isInstanceOf(RuntimeLevelException.class);
    }

    /**
     * Checks that only the chunk folders and the manifest of the chosen dimension are extracted, and that
     * {@code chunks.dat} is never extracted.
     *
     * @param dir a temporary directory
     * @throws Exception if the test fails
     */
    @Test
    void extractsOnlyTheChunkDataOfTheDimension(@TempDir Path dir) throws Exception {
        var archive = dir.resolve("world.zip");
        var entries = new LinkedHashMap<String, String>();
        entries.put("world/level.dat", "x");
        entries.put("world/region/r.0.0.mca", "overworld");
        entries.put("world/DIM-1/region/r.0.0.mca", "nether");
        entries.put("world/DIM-1/entities/r.0.0.mca", "entities");
        entries.put("world/DIM-1/poi/r.0.0.mca", "poi");
        entries.put("world/DIM-1/data/raids.dat", "raids");
        entries.put("world/DIM-1/data/chunks.dat", "forced");
        entries.put("world/DIM-1/" + LevelCopier.MANIFEST, "{}");
        entries.put("world/DIM-1/other/file.txt", "other");
        zip(archive, entries);

        var withoutData = dir.resolve("without");
        LevelCopier.extractArchive(archive, "minecraft:the_nether", withoutData, false, LIMITS);
        assertThat(Files.readString(withoutData.resolve("region/r.0.0.mca"))).isEqualTo("nether");
        assertThat(withoutData.resolve("entities/r.0.0.mca")).exists();
        assertThat(withoutData.resolve("poi/r.0.0.mca")).exists();
        assertThat(withoutData.resolve(LevelCopier.MANIFEST)).exists();
        assertThat(withoutData.resolve("data")).doesNotExist();
        assertThat(withoutData.resolve("other")).doesNotExist();
        assertThat(withoutData.resolve("level.dat")).doesNotExist();

        var withData = dir.resolve("with");
        LevelCopier.extractArchive(archive, "minecraft:the_nether", withData, true, LIMITS);
        assertThat(withData.resolve("data/raids.dat")).exists();
        assertThat(withData.resolve("data/chunks.dat")).doesNotExist();
    }

    /**
     * Checks that an archive with an unsafe entry is refused, even if the entry would not be extracted.
     *
     * @param dir a temporary directory
     * @throws IOException if the archive cannot be written
     */
    @Test
    void unsafeEntryRefusesTheArchive(@TempDir Path dir) throws IOException {
        var archive = dir.resolve("evil.zip");
        zip(archive, Map.of("region/r.0.0.mca", "ok", "../../evil.txt", "evil"));

        assertThatThrownBy(() -> LevelCopier.extractArchive(archive, null, dir.resolve("out"), false, LIMITS))
                .isInstanceOf(RuntimeLevelException.class)
                .extracting(e -> ((RuntimeLevelException) e).reason()).isEqualTo(RuntimeLevelException.Reason.ARCHIVE_INVALID);
        assertThat(dir.resolve("evil.txt")).doesNotExist();
        assertThat(dir.getParent().resolve("evil.txt")).doesNotExist();
    }

    /**
     * Checks that the entry and byte limits are enforced, with the bytes counted while they are written.
     *
     * @param dir a temporary directory
     * @throws IOException if the archive cannot be written
     */
    @Test
    void limitsAreEnforced(@TempDir Path dir) throws IOException {
        var archive = dir.resolve("big.zip");
        zip(archive, Map.of("region/r.0.0.mca", "a".repeat(5000), "region/r.0.1.mca", "b"));

        assertThatThrownBy(() -> LevelCopier.extractArchive(archive, null, dir.resolve("entries"), false, new LevelCopier.Limits(1, 1_000_000)))
                .isInstanceOf(RuntimeLevelException.class).hasMessageContaining("entries");
        assertThatThrownBy(() -> LevelCopier.extractArchive(archive, null, dir.resolve("bytes"), false, new LevelCopier.Limits(10, 1000)))
                .isInstanceOf(RuntimeLevelException.class).hasMessageContaining("bytes");
    }

    /**
     * Checks that a folder copy takes the chunk folders, skips {@code chunks.dat} and other folders, and takes the
     * data folder only if asked.
     *
     * @param dir a temporary directory
     * @throws IOException if the files cannot be written
     */
    @Test
    void folderCopyTakesOnlyTheChunkData(@TempDir Path dir) throws IOException {
        var source = dir.resolve("source");
        for (var file : List.of("region/r.0.0.mca", "entities/r.0.0.mca", "poi/r.0.0.mca", "data/raids.dat", "data/chunks.dat", "other/file.txt")) {
            Files.createDirectories(source.resolve(file).getParent());
            Files.writeString(source.resolve(file), file);
        }

        LevelCopier.copyFolder(source, dir.resolve("without"), false);
        LevelCopier.copyFolder(source, dir.resolve("with"), true);

        assertThat(dir.resolve("without/region/r.0.0.mca")).exists();
        assertThat(dir.resolve("without/entities/r.0.0.mca")).exists();
        assertThat(dir.resolve("without/poi/r.0.0.mca")).exists();
        assertThat(dir.resolve("without/data")).doesNotExist();
        assertThat(dir.resolve("without/other")).doesNotExist();
        assertThat(dir.resolve("with/data/raids.dat")).exists();
        assertThat(dir.resolve("with/data/chunks.dat")).doesNotExist();
    }

    /**
     * Checks that a copy of a folder or of an archive takes no file of a level whose folder is inside the folder of the
     * copied level.
     *
     * @param dir a temporary directory
     * @throws Exception if the test fails
     */
    @Test
    void copiesLeaveOutOtherLevels(@TempDir Path dir) throws Exception {
        var source = dir.resolve("source");
        var entries = new LinkedHashMap<String, String>();
        for (var file : List.of("region/r.0.0.mca", "region/region/r.0.0.mca", "data/raids.dat", "data/b/data/raids.dat", "data/region/r.0.0.mca")) {
            Files.createDirectories(source.resolve(file).getParent());
            Files.writeString(source.resolve(file), file);
            entries.put(file, file);
        }

        entries.remove("data/region/r.0.0.mca");
        zip(dir.resolve("level.zip"), entries);

        try (var log = LogCapture.atlantis()) {
            LevelCopier.copyFolder(source, dir.resolve("folder"), true);
            LevelCopier.extractArchive(dir.resolve("level.zip"), null, dir.resolve("archive"), true, LIMITS);

            assertThat(log.events(org.apache.logging.log4j.Level.INFO)).hasSize(2).allSatisfy(event -> assertThat(event.getMessage().getFormattedMessage()).contains("leaves this out", "region/region", "data/b"));
        }

        for (var copy : List.of("folder", "archive")) {
            assertThat(dir.resolve(copy).resolve("region/r.0.0.mca")).exists();
            assertThat(dir.resolve(copy).resolve("data/raids.dat")).exists();
            assertThat(dir.resolve(copy).resolve("region/region")).doesNotExist();
            assertThat(dir.resolve(copy).resolve("data/b")).doesNotExist();
            assertThat(dir.resolve(copy).resolve("data/region")).doesNotExist();
        }
    }

    /**
     * Checks that sections that hold only air are not counted as sections with blocks.
     */
    @Test
    void airSectionsAreNotBlocks() {
        assertThat(LevelCopier.blockSections(chunk(current(), -4, 5))).containsExactly(-4, 5);
    }

    /**
     * Checks that chunks within the height pass, and chunks with blocks outside it are refused unless allowed.
     *
     * @param dir a temporary directory
     * @throws Exception if the test fails
     */
    @Test
    void heightIsCheckedAgainstTheChunks(@TempDir Path dir) throws Exception {
        var inside = dir.resolve("inside");
        writeChunk(inside, chunk(current(), -4, 19));
        LevelCopier.check(inside, -64, 384, false, "inside");

        var outside = dir.resolve("outside");
        writeChunk(outside, chunk(current(), -4, 19));
        assertThatThrownBy(() -> LevelCopier.check(outside, 0, 256, false, "outside"))
                .isInstanceOf(RuntimeLevelException.class)
                .extracting(e -> ((RuntimeLevelException) e).reason()).isEqualTo(RuntimeLevelException.Reason.HEIGHT_MISMATCH);
        LevelCopier.check(outside, 0, 256, true, "outside");
    }

    /**
     * Checks that partly generated chunks are not sampled, so they cannot hide blocks outside the height.
     *
     * @param dir a temporary directory
     * @throws Exception if the test fails
     */
    @Test
    void partlyGeneratedChunksAreNotSampled(@TempDir Path dir) throws Exception {
        var proto = chunk(current());
        proto.putString("Status", "minecraft:structure_starts");
        var protoOnly = dir.resolve("proto");
        writeChunk(protoOnly, proto);

        assertThat(LevelCopier.sample(protoOnly.resolve("region"))).isNull();
        assertThat(LevelCopier.isFullOrOld(chunk(current(), 0))).isTrue();
        var old = new CompoundTag();
        old.put("Level", new CompoundTag());
        assertThat(LevelCopier.isFullOrOld(old)).isTrue();
    }

    /**
     * Checks that chunks or a manifest from a newer game are always refused.
     *
     * @param dir a temporary directory
     * @throws Exception if the test fails
     */
    @Test
    void newerDataIsRefused(@TempDir Path dir) throws Exception {
        var chunks = dir.resolve("chunks");
        writeChunk(chunks, chunk(current() + 100, 0));
        assertThatThrownBy(() -> LevelCopier.check(chunks, -64, 384, true, "chunks"))
                .isInstanceOf(RuntimeLevelException.class)
                .extracting(e -> ((RuntimeLevelException) e).reason()).isEqualTo(RuntimeLevelException.Reason.DATA_VERSION_NEWER);

        var manifest = dir.resolve("manifest");
        Files.createDirectories(manifest);
        Files.writeString(manifest.resolve(LevelCopier.MANIFEST), "{\"data_version\": " + (current() + 100) + "}");
        assertThatThrownBy(() -> LevelCopier.check(manifest, -64, 384, true, "manifest"))
                .isInstanceOf(RuntimeLevelException.class)
                .extracting(e -> ((RuntimeLevelException) e).reason()).isEqualTo(RuntimeLevelException.Reason.DATA_VERSION_NEWER);
    }

    /**
     * Checks that a manifest with another height is refused unless allowed.
     *
     * @param dir a temporary directory
     * @throws Exception if the test fails
     */
    @Test
    void manifestHeightIsChecked(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(LevelCopier.MANIFEST), "{\"min_y\": 0, \"height\": 256}");

        LevelCopier.check(dir, 0, 256, false, "same");
        assertThatThrownBy(() -> LevelCopier.check(dir, -64, 384, false, "different"))
                .isInstanceOf(RuntimeLevelException.class)
                .extracting(e -> ((RuntimeLevelException) e).reason()).isEqualTo(RuntimeLevelException.Reason.HEIGHT_MISMATCH);
        LevelCopier.check(dir, -64, 384, true, "allowed");
    }
}
