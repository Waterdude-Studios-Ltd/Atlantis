package de.waterdu.atlantis.level.runtime.file;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.level.runtime.RuntimeLevelException;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.ChunkStorage;
import net.minecraft.world.level.chunk.storage.EntityStorage;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * Copies a level that is loaded. The level is saved on the server thread first. Then every chunk, entity section and
 * POI section is read through the level's own IO workers, which also serve writes that are not on disk yet, and
 * written into a staging folder. Each part is whole, but the parts are read one after another while the level keeps
 * running, so the copy is like a backup of a running world.
 */
@ApiStatus.Internal
public final class LiveLevelCopy {

    private static final Pattern REGION_FILE = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    private static final long READ_TIMEOUT_SECONDS = 60L;
    private static final String DATA = "data";
    private static final String FORCED_CHUNKS = "chunks.dat";

    private LiveLevelCopy() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * What the copy reads from a loaded level.
     *
     * @param level the level
     * @param folder the dimension folder of the level
     * @param chunks the chunk storage of the level
     * @param entities the entity storage of the level, or {@code null} if it is not a normal entity storage
     * @param poi the POI storage of the level
     * @param data the saved data files of the level, by file name, read on the server thread
     * @param manifest the manifest of the level, or {@code null}
     */
    public record Source(ServerLevel level, Path folder, ChunkStorage chunks, @Nullable SimpleRegionStorage entities, SimpleRegionStorage poi, Map<String, byte[]> data, byte @Nullable [] manifest) {}

    /**
     * Saves a loaded level and collects what the copy needs. Call this on the server thread between two ticks. It
     * blocks until the chunks and entities are on disk, which can take a while for a large level.
     *
     * @param level the level to copy
     * @param folder the dimension folder of the level
     * @param includeData {@code true} to also read the saved data files, except {@code chunks.dat}
     * @return the source of the copy
     * @throws IOException if a saved data file cannot be read
     */
    public static Source snapshot(ServerLevel level, Path folder, boolean includeData) throws IOException {
        AtlantisLogger.info("Saving the level {} before copying it", level.dimension().location());
        level.save(null, true, false);
        var data = new LinkedHashMap<String, byte[]>();
        var dataFolder = folder.resolve(DATA);
        if (includeData && Files.isDirectory(dataFolder)) {
            try (var files = Files.list(dataFolder)) {
                for (var file : files.filter(Files::isRegularFile).toList()) {
                    var name = file.getFileName().toString();
                    if (!name.equals(FORCED_CHUNKS) && LevelFiles.isOwn(DATA + "/" + name)) {
                        data.put(name, Files.readAllBytes(file));
                    }
                }
            }
        }

        var manifestFile = folder.resolve(LevelCopier.MANIFEST);
        var manifest = Files.isRegularFile(manifestFile) ? Files.readAllBytes(manifestFile) : null;
        var entities = level.entityManager.permanentStorage instanceof EntityStorage storage ? storage.simpleRegionStorage : null;
        if (entities == null) {
            AtlantisLogger.warn("The level {} does not use the normal entity storage, so its entities are not copied", level.dimension().location());
        }

        return new Source(level, folder, level.getChunkSource().chunkMap, entities, level.getPoiManager().simpleRegionStorage, data, manifest);
    }

    /**
     * Copies a loaded level into the staging folder. Call this off the server thread. Between region files it checks
     * that the level is still loaded, and every read has a timeout, because the workers of a closed level drop reads.
     *
     * @param source the source from {@link #snapshot}
     * @param staging the staging folder, which must not exist
     * @param stillLoaded tells if the level is still the loaded level
     * @throws RuntimeLevelException if the level was removed during the copy or a read timed out
     * @throws IOException if a file cannot be written
     */
    public static void copy(Source source, Path staging, BooleanSupplier stillLoaded) throws RuntimeLevelException, IOException {
        Files.createDirectories(staging);
        var regionFolder = source.folder().resolve("region");
        List<Path> files = new ArrayList<>();
        if (Files.isDirectory(regionFolder)) {
            try (var list = Files.list(regionFolder)) {
                files = list.filter(path -> REGION_FILE.matcher(path.getFileName().toString()).matches()).sorted(Comparator.comparing(Path::toString)).toList();
            }
        }

        var key = source.level().dimension().location();
        try (var chunkWriter = new RegionWriter(staging.resolve("region"));
             var entityWriter = new RegionWriter(staging.resolve("entities"));
             var poiWriter = new RegionWriter(staging.resolve("poi"))) {
            var copied = 0;
            for (var file : files) {
                if (!stillLoaded.getAsBoolean()) {
                    throw new RuntimeLevelException(RuntimeLevelException.Reason.SOURCE_INVALID, "The level " + key + " was removed during the copy");
                }

                var matcher = REGION_FILE.matcher(file.getFileName().toString());
                if (!matcher.matches()) {
                    continue;
                }

                var regionX = Integer.parseInt(matcher.group(1));
                var regionZ = Integer.parseInt(matcher.group(2));
                var reads = new ArrayList<CompletableFuture<Optional<CompoundTag>>>(1024);
                for (var index = 0; index < 1024; index++) {
                    reads.add(source.chunks().read(new ChunkPos(regionX * 32 + (index & 31), regionZ * 32 + (index >> 5))));
                }

                for (var index = 0; index < 1024; index++) {
                    var chunk = LiveLevelCopy.await(reads.get(index), key.toString());
                    if (chunk == null) {
                        continue;
                    }

                    var pos = new ChunkPos(regionX * 32 + (index & 31), regionZ * 32 + (index >> 5));
                    chunkWriter.write(pos, chunk);

                    var entities = source.entities() == null ? null : LiveLevelCopy.await(source.entities().read(pos), key.toString());
                    if (entities != null) {
                        entityWriter.write(pos, entities);
                    }

                    var poi = LiveLevelCopy.await(source.poi().read(pos), key.toString());
                    if (poi != null) {
                        poiWriter.write(pos, poi);
                    }

                    copied++;
                }
            }

            AtlantisLogger.info("Copied {} chunks of the loaded level {}", copied, key);
        }

        if (!source.data().isEmpty()) {
            var data = staging.resolve(DATA);
            Files.createDirectories(data);

            for (var entry : source.data().entrySet()) {
                Files.write(data.resolve(entry.getKey()), entry.getValue());
            }
        }

        if (source.manifest() != null) {
            Files.write(staging.resolve(LevelCopier.MANIFEST), source.manifest());
        }
    }

    /**
     * Waits for a read with a timeout.
     *
     * @param read the read
     * @param level the level id, for messages
     * @return the result of the read, or {@code null} if there is no data
     * @throws RuntimeLevelException if the read failed or timed out
     */
    private static @Nullable CompoundTag await(CompletableFuture<Optional<CompoundTag>> read, String level) throws RuntimeLevelException {
        try {
            return read.get(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS).orElse(null);
        } catch (TimeoutException e) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.SOURCE_INVALID, "Reading the level " + level + " timed out. It may have been closed during the copy.", e);
        } catch (ExecutionException e) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.SOURCE_INVALID, "Cannot read the level " + level + ": " + e.getCause(), e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeLevelException(RuntimeLevelException.Reason.SOURCE_INVALID, "The copy of the level " + level + " was interrupted", e);
        }
    }

    /**
     * Writes chunk tags into the region files of a folder. It opens each region file once and closes them all at the
     * end.
     */
    private static final class RegionWriter implements AutoCloseable {

        private static final RegionStorageInfo INFO = new RegionStorageInfo("atlantis_copy", Level.OVERWORLD, "copy");

        private final Path folder;
        private final Map<Long, RegionFile> files = new HashMap<>();

        /**
         * Creates a writer for a folder. The folder is created with the first write.
         *
         * @param folder the folder of the region files
         */
        private RegionWriter(Path folder) {
            this.folder = folder;
        }

        /**
         * Writes a tag at a chunk position.
         *
         * @param pos the chunk position
         * @param tag the tag
         * @throws IllegalStateException if the region file cannot be written
         */
        private void write(ChunkPos pos, CompoundTag tag) {
            try {
                var region = this.files.get(ChunkPos.asLong(pos.getRegionX(), pos.getRegionZ()));
                if (region == null) {
                    Files.createDirectories(this.folder);
                    region = new RegionFile(INFO, this.folder.resolve("r." + pos.getRegionX() + "." + pos.getRegionZ() + ".mca"), this.folder, false);
                    this.files.put(ChunkPos.asLong(pos.getRegionX(), pos.getRegionZ()), region);
                }

                try (var out = region.getChunkDataOutputStream(pos)) {
                    NbtIo.write(tag, out);
                }
            } catch (IOException e) {
                throw new IllegalStateException("Cannot write the chunk " + pos + " into " + this.folder, e);
            }
        }

        /**
         * Closes every region file.
         *
         * @throws IOException if a region file cannot be closed
         */
        @Override
        public void close() throws IOException {
            IOException failure = null;
            for (var region : this.files.values()) {
                try {
                    region.close();
                } catch (IOException e) {
                    failure = e;
                }
            }

            this.files.clear();

            if (failure != null) {
                throw failure;
            }
        }
    }
}
