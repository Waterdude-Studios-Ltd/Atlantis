package de.waterdu.atlantis.level.runtime.file;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.level.runtime.RuntimeLevelException;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/**
 * Copies the chunk data of a level from a dimension folder or from a {@code .zip} archive into a staging folder, and
 * checks it before the level uses it. Only the {@code region}, {@code entities} and {@code poi} folders are copied,
 * plus the {@code data} folder if asked, but never its {@code chunks.dat}.
 */
@ApiStatus.Internal
public final class LevelCopier {

    /**
     * The name of the optional file that describes the copied level.
     */
    static final String MANIFEST = "atlantis_level.json";

    private static final List<String> FOLDERS = List.of("region", "entities", "poi");
    private static final String DATA = "data";
    private static final String FORCED_CHUNKS = "chunks.dat";
    private static final int SAMPLE_CHUNKS = 16;
    private static final int FIRST_DATA_VERSION_WITH_NEW_HEIGHT = 2860;
    private static final Pattern REGION_FILE = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    private static final Set<String> AIR = Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air");

    private LevelCopier() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * The limits of an archive.
     *
     * @param maxEntries the maximum number of entries in the archive
     * @param maxBytes the maximum number of bytes that are extracted
     */
    public record Limits(int maxEntries, long maxBytes) {}

    /**
     * Where the dimension folder is in an archive.
     *
     * @param worldSave {@code true} if the archive is a full world save with {@code level.dat}
     * @param prefix the path of the dimension folder in the archive, empty or ending with {@code /}
     */
    record Layout(boolean worldSave, String prefix) {}

    /**
     * The values that a sample of the copied chunks found.
     *
     * @param chunks the number of chunks that were read
     * @param minDataVersion the lowest data version
     * @param maxDataVersion the highest data version
     * @param minBlockSection the lowest section with blocks other than air, or {@code null} if there is none
     * @param maxBlockSection the highest section with blocks other than air, or {@code null} if there is none
     */
    record Sample(int chunks, int minDataVersion, int maxDataVersion, @Nullable Integer minBlockSection, @Nullable Integer maxBlockSection) {}

    /**
     * Copies the chunk data of a dimension folder into the staging folder. Symbolic links are skipped, and so are the
     * files that do not belong to the level ({@link LevelFiles}), such as those of a level below its key.
     *
     * @param source the dimension folder to copy
     * @param staging the staging folder, which must not exist
     * @param includeData {@code true} to also copy the {@code data} folder, except {@code chunks.dat}
     * @throws IOException if a file cannot be copied
     */
    public static void copyFolder(Path source, Path staging, boolean includeData) throws IOException {
        Files.createDirectories(staging);

        for (var entry : LevelFiles.entries(source)) {
            var folder = entry.split("/")[0];
            if (!FOLDERS.contains(folder) && !(includeData && folder.equals(DATA))) {
                continue;
            }

            try (var walk = Files.walk(source.resolve(entry))) {
                for (var path : walk.toList()) {
                    if (Files.isSymbolicLink(path)) {
                        continue;
                    }

                    var relative = source.relativize(path);
                    if (relative.equals(Path.of(DATA, FORCED_CHUNKS))) {
                        continue;
                    }

                    var target = staging.resolve(relative.toString());
                    if (Files.isDirectory(path)) {
                        Files.createDirectories(target);
                    } else if (Files.isRegularFile(path)) {
                        Files.createDirectories(target.getParent());
                        Files.copy(path, target);
                    }
                }
            }
        }

        LevelFiles.logLeftOut(source, LevelFiles.leftOut(source, includeData));
        var manifest = source.resolve(MANIFEST);
        if (Files.isRegularFile(manifest) && !Files.isSymbolicLink(manifest)) {
            Files.copy(manifest, staging.resolve(MANIFEST));
        }
    }

    /**
     * Checks an entry name of an archive and normalizes it. Names with backslashes, colons, absolute paths, empty
     * segments, {@code .} or {@code ..} segments, or control characters are refused.
     *
     * @param name the entry name
     * @return the name without a trailing {@code /}
     * @throws RuntimeLevelException if the name is not safe
     */
    static String normalize(String name) throws RuntimeLevelException {
        var trimmed = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
        var unsafe = trimmed.isEmpty() || trimmed.startsWith("/") || trimmed.contains("\\") || trimmed.contains(":") || trimmed.chars().anyMatch(c -> c < 0x20);
        if (!unsafe) {
            for (var segment : trimmed.split("/", -1)) {
                if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                    unsafe = true;
                    break;
                }
            }
        }

        if (unsafe) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.ARCHIVE_INVALID, "The archive has an entry with a name that is not safe: " + name);
        }

        return trimmed;
    }

    /**
     * Finds the dimension folder in the entry names of an archive. A {@code level.dat} at the root or in one top-level
     * folder makes the archive a world save, and the dimension picks the folder in it. Otherwise a {@code region}
     * folder at the root or in one top-level folder makes the archive a dimension folder.
     *
     * @param names the normalized entry names
     * @param dimension the dimension to copy from a world save, for example {@code minecraft:the_nether}, or
     *     {@code null} for the overworld
     * @return the layout
     * @throws RuntimeLevelException if no layout matches, if it is not clear which folder to use, or if the world save
     *     has no region folder for the dimension
     */
    static Layout detectLayout(Collection<String> names, @Nullable String dimension) throws RuntimeLevelException {
        var worldRoots = new HashSet<String>();
        var regionRoots = new HashSet<String>();
        for (var name : names) {
            var segments = name.split("/");
            if (segments.length == 1 && segments[0].equals("level.dat")) {
                worldRoots.add("");
            } else if (segments.length == 2 && segments[1].equals("level.dat")) {
                worldRoots.add(segments[0] + "/");
            }

            if (segments[0].equals("region")) {
                regionRoots.add("");
            } else if (segments.length > 1 && segments[1].equals("region")) {
                regionRoots.add(segments[0] + "/");
            }
        }

        if (worldRoots.size() > 1) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.ARCHIVE_INVALID, "The archive has more than one level.dat: " + worldRoots);
        }

        if (worldRoots.size() == 1) {
            var root = worldRoots.iterator().next();
            var prefix = root + LevelCopier.worldSaveFolder(dimension);
            if (names.stream().noneMatch(name -> name.startsWith(prefix + "region/"))) {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.ARCHIVE_INVALID, "The world save in the archive has no region folder for the dimension " + (dimension == null ? "minecraft:overworld" : dimension));
            }
            return new Layout(true, prefix);
        }

        if (regionRoots.size() > 1) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.ARCHIVE_INVALID, "The archive has more than one region folder: " + regionRoots);
        }

        if (regionRoots.size() == 1) {
            if (dimension != null) {
                AtlantisLogger.warn("The archive is a single dimension folder, so the dimension {} is ignored", dimension);
            }
            return new Layout(false, regionRoots.iterator().next());
        }

        throw new RuntimeLevelException(RuntimeLevelException.Reason.ARCHIVE_INVALID, "The archive has neither a level.dat nor a region folder");
    }

    /**
     * Gets the folder of a dimension in a world save.
     *
     * @param dimension the dimension, or {@code null} for the overworld
     * @return the folder, empty or ending with {@code /}
     * @throws RuntimeLevelException if the dimension is not a valid id
     */
    private static String worldSaveFolder(@Nullable String dimension) throws RuntimeLevelException {
        if (dimension == null) {
            return "";
        }

        var location = ResourceLocation.tryParse(dimension.toLowerCase(Locale.ROOT));
        if (location == null) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.SOURCE_INVALID, "The dimension " + dimension + " is not a valid id");
        }

        if (location.equals(Level.OVERWORLD.location())) {
            return "";
        }

        if (location.equals(Level.NETHER.location())) {
            return "DIM-1/";
        }

        if (location.equals(Level.END.location())) {
            return "DIM1/";
        }

        return "dimensions/" + location.getNamespace() + "/" + location.getPath() + "/";
    }

    /**
     * Extracts the chunk data of one dimension from an archive into the staging folder. Every entry name is checked
     * first. The number of entries and the number of extracted bytes are limited; the bytes are counted while they
     * are written, not taken from the archive.
     *
     * @param archive the archive
     * @param dimension the dimension to copy from a world save, or {@code null} for the overworld
     * @param staging the staging folder, which must not exist
     * @param includeData {@code true} to also extract the {@code data} folder, except {@code chunks.dat}
     * @param limits the limits of the archive
     * @throws RuntimeLevelException if the archive is not valid or goes over a limit
     * @throws IOException if the archive cannot be read or a file cannot be written
     */
    public static void extractArchive(Path archive, @Nullable String dimension, Path staging, boolean includeData, Limits limits) throws RuntimeLevelException, IOException {
        try (var zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            if (zip.size() > limits.maxEntries()) {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.ARCHIVE_INVALID, "The archive has " + zip.size() + " entries, more than the limit of " + limits.maxEntries());
            }

            var names = new ArrayList<String>();
            for (var entries = zip.entries(); entries.hasMoreElements(); ) {
                names.add(LevelCopier.normalize(entries.nextElement().getName()));
            }

            var layout = LevelCopier.detectLayout(names, dimension);
            var folders = new ArrayList<>(FOLDERS);
            if (includeData) {
                folders.add(DATA);
            }

            Files.createDirectories(staging);
            var root = staging.toAbsolutePath().normalize();
            var leftOut = new ArrayList<String>();
            var written = 0L;
            var buffer = new byte[65536];
            for (var entries = zip.entries(); entries.hasMoreElements(); ) {
                var entry = entries.nextElement();
                var name = LevelCopier.normalize(entry.getName());
                if (!name.startsWith(layout.prefix()) || name.length() == layout.prefix().length()) {
                    continue;
                }

                var relative = name.substring(layout.prefix().length());
                var top = relative.split("/")[0];
                if (folders.contains(top) && !LevelFiles.isOwn(relative)) {
                    leftOut.add(relative);
                    continue;
                }

                var selected = (folders.contains(top) && !relative.equals(DATA + "/" + FORCED_CHUNKS)) || relative.equals(MANIFEST);
                if (!selected) {
                    continue;
                }

                var target = root.resolve(relative).normalize();
                if (!target.startsWith(root) || target.equals(root)) {
                    throw new RuntimeLevelException(RuntimeLevelException.Reason.ARCHIVE_INVALID, "The archive entry " + entry.getName() + " points outside the level folder");
                }

                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                    continue;
                }

                Files.createDirectories(target.getParent());

                try (InputStream in = zip.getInputStream(entry); OutputStream out = Files.newOutputStream(target)) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        written += read;
                        if (written > limits.maxBytes()) {
                            throw new RuntimeLevelException(RuntimeLevelException.Reason.ARCHIVE_INVALID, "The archive extracts to more than the limit of " + limits.maxBytes() + " bytes");
                        }

                        out.write(buffer, 0, read);
                    }
                }
            }

            LevelFiles.logLeftOut(archive, leftOut);
        }
    }

    /**
     * Checks the copied data in a staging folder against the height of the dimension type of the level. The manifest
     * is checked if there is one, then up to {@value #SAMPLE_CHUNKS} chunks are read. A data version newer than the
     * game is always refused. Blocks outside the height are refused unless {@code allowHeightMismatch}.
     *
     * @param staging the staging folder
     * @param minY the lowest block of the dimension type of the level
     * @param height the height of the dimension type of the level
     * @param allowHeightMismatch {@code true} to accept blocks outside the height, which are lost
     * @param source a description of the source for messages
     * @throws RuntimeLevelException if the data cannot be used
     * @throws IOException if the data cannot be read
     */
    public static void check(Path staging, int minY, int height, boolean allowHeightMismatch, String source) throws RuntimeLevelException, IOException {
        var current = SharedConstants.getCurrentVersion().getDataVersion().getVersion();
        var manifest = LevelCopier.readManifest(staging);
        if (manifest != null) {
            if (manifest.has("data_version") && manifest.get("data_version").getAsInt() > current) {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.DATA_VERSION_NEWER, source + " was saved by a newer game (data version " + manifest.get("data_version").getAsInt() + ", this game " + current + ")");
            }

            if (manifest.has("min_y") && manifest.has("height") && (manifest.get("min_y").getAsInt() != minY || manifest.get("height").getAsInt() != height) && !allowHeightMismatch) {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.HEIGHT_MISMATCH, source + " has the height " + manifest.get("min_y").getAsInt() + " to " + (manifest.get("min_y").getAsInt() + manifest.get("height").getAsInt() - 1) + ", but the dimension type has " + minY + " to " + (minY + height - 1));
            }
        }

        var sample = LevelCopier.sample(staging.resolve("region"));
        if (sample == null) {
            AtlantisLogger.warn("{} has no chunks to check", source);
            return;
        }

        if (sample.maxDataVersion() > current) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.DATA_VERSION_NEWER, source + " was saved by a newer game (data version " + sample.maxDataVersion() + ", this game " + current + ")");
        }

        if (sample.minDataVersion() < FIRST_DATA_VERSION_WITH_NEW_HEIGHT) {
            AtlantisLogger.warn("{} has chunks from before Minecraft 1.18. Their height cannot be checked, and the game upgrades them when they load.", source);
            return;
        }

        if (sample.minDataVersion() < current) {
            AtlantisLogger.info("{} has chunks from an older game. The game upgrades them when they load, which is slower.", source);
        }

        if (sample.minBlockSection() == null || sample.maxBlockSection() == null) {
            return;
        }

        var minSection = minY >> 4;
        var maxSection = (minY + height - 1) >> 4;
        if ((sample.minBlockSection() < minSection || sample.maxBlockSection() > maxSection) && !allowHeightMismatch) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.HEIGHT_MISMATCH, source + " has blocks from Y " + (sample.minBlockSection() * 16) + " to " + (sample.maxBlockSection() * 16 + 15) + ", which is outside the height of the dimension type (" + minY + " to " + (minY + height - 1) + "). Use a dimension type with that height, or allow the mismatch to lose those blocks.");
        }
    }

    /**
     * Reads the manifest in a folder.
     *
     * @param folder the folder
     * @return the manifest, or {@code null} if there is none
     * @throws RuntimeLevelException if the manifest is not valid JSON
     * @throws IOException if the manifest cannot be read
     */
    static @Nullable JsonObject readManifest(Path folder) throws RuntimeLevelException, IOException {
        var file = folder.resolve(MANIFEST);
        if (!Files.isRegularFile(file)) {
            return null;
        }

        try {
            return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.SOURCE_INVALID, MANIFEST + " is not a valid JSON object: " + e.getMessage(), e);
        }
    }

    /**
     * Checks if a chunk is fully generated, or is from before Minecraft 1.18. Chunks at the edge of a level are often
     * only partly generated and have no blocks yet, so they say nothing about the height of the level.
     *
     * @param chunk the chunk tag
     * @return {@code true} if the chunk is fully generated or old
     */
    static boolean isFullOrOld(CompoundTag chunk) {
        if (chunk.contains("Level", Tag.TAG_COMPOUND)) {
            return true;
        }

        var status = chunk.getString("Status");
        return status.equals("minecraft:full") || status.equals("full");
    }

    /**
     * Reads up to {@value #SAMPLE_CHUNKS} fully generated chunks of a region folder. Only call this on a copy, because
     * the region file reader can change the files it opens.
     *
     * @param regionFolder the region folder
     * @return the sample, or {@code null} if the folder has no fully generated chunks
     * @throws IOException if a region file cannot be read
     */
    static @Nullable Sample sample(Path regionFolder) throws IOException {
        if (!Files.isDirectory(regionFolder)) {
            return null;
        }

        List<Path> files;
        try (var list = Files.list(regionFolder)) {
            files = list.filter(path -> REGION_FILE.matcher(path.getFileName().toString()).matches()).sorted(Comparator.comparing(Path::toString)).toList();
        }

        var chunks = 0;
        var minVersion = Integer.MAX_VALUE;
        var maxVersion = Integer.MIN_VALUE;
        Integer minSection = null;
        Integer maxSection = null;
        var info = new RegionStorageInfo("atlantis_copy", Level.OVERWORLD, "chunk");
        for (var file : files) {
            var matcher = REGION_FILE.matcher(file.getFileName().toString());
            if (!matcher.matches()) {
                continue;
            }

            var regionX = Integer.parseInt(matcher.group(1));
            var regionZ = Integer.parseInt(matcher.group(2));
            try (var region = new RegionFile(info, file, regionFolder, false)) {
                for (var index = 0; index < 1024 && chunks < SAMPLE_CHUNKS; index++) {
                    var pos = new ChunkPos(regionX * 32 + (index & 31), regionZ * 32 + (index >> 5));
                    if (!region.doesChunkExist(pos)) {
                        continue;
                    }

                    try (var in = region.getChunkDataInputStream(pos)) {
                        if (in == null) {
                            continue;
                        }

                        var tag = NbtIo.read(in);
                        if (!LevelCopier.isFullOrOld(tag)) {
                            continue;
                        }

                        chunks++;
                        var version = tag.getInt("DataVersion");
                        minVersion = Math.min(minVersion, version);
                        maxVersion = Math.max(maxVersion, version);

                        for (var section : LevelCopier.blockSections(tag)) {
                            minSection = minSection == null ? section : Math.min(minSection, section);
                            maxSection = maxSection == null ? section : Math.max(maxSection, section);
                        }
                    }
                }
            }

            if (chunks >= SAMPLE_CHUNKS) {
                break;
            }
        }

        return chunks == 0 ? null : new Sample(chunks, minVersion, maxVersion, minSection, maxSection);
    }

    /**
     * Lists the sections of a chunk that hold blocks other than air.
     *
     * @param chunk the chunk tag
     * @return the Y of each section with blocks
     */
    static List<Integer> blockSections(CompoundTag chunk) {
        var result = new ArrayList<Integer>();
        var sections = chunk.getList("sections", Tag.TAG_COMPOUND);
        for (var i = 0; i < sections.size(); i++) {
            var section = sections.getCompound(i);
            if (!section.contains("block_states", Tag.TAG_COMPOUND)) {
                continue;
            }

            var palette = section.getCompound("block_states").getList("palette", Tag.TAG_COMPOUND);
            var onlyAir = true;
            for (var j = 0; j < palette.size(); j++) {
                if (!AIR.contains(palette.getCompound(j).getString("Name"))) {
                    onlyAir = false;
                    break;
                }
            }

            if (!onlyAir) {
                result.add((int) section.getByte("Y"));
            }
        }
        return result;
    }
}
