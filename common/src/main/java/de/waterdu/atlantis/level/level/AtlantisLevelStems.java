package de.waterdu.atlantis.level.level;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.impl.common.event.registry.RegistryInjectEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.WorldFiles;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Holds the keys of the level stems that Atlantis keeps stable. Vanilla gives a world with a level stem other than the
 * three vanilla ones, or with a changed vanilla level stem, an experimental world-gen lifecycle, and the client then
 * shows the experimental settings warning. The mixin on {@code WorldDimensions} uses {@link #stability} and
 * {@link #vanillaCount} to keep these level stems stable. The keys come from two sources:
 * <ul>
 *     <li>The level stems that listeners of {@link UEvent#REGISTRY_INJECT} registered through the payload in the last
 *     load of the level stem registry: the static Atlantis levels and every level stem that an addon registers. Each
 *     load replaces them.</li>
 *     <li>The saved level stems of the world that opens: every level stem that was ever registered through the
 *     payload for that world, from {@code world/atlantis/level_stems.json}. A world keeps the level stems of levels
 *     that are gone (a level removed from the config, an addon removed), and vanilla would mark them experimental.
 *     {@code MixinLevelStorageAccess} opens the world when its {@code level.dat} is read, before the load of the
 *     registries: at a load, at a Re-Create, on a dedicated server and in the world tools. A new world (the Create
 *     World screen, {@code createFreshLevel}) has no saved level stems, so the client mixins open a new world.</li>
 * </ul>
 * {@link #save(Path, Collection)} adds the keys that a world holds to its file, before each write of its
 * {@code level.dat} ({@code MixinLevelStorageAccess}) and when its server starts. The file never loses a key: a baked
 * world keeps every saved level stem, so {@code level.dat} does not lose one, and an older {@code level.dat}, such as
 * {@code level.dat_old} or a backup, can still hold it. The state is one immutable record behind an atomic reference,
 * so any thread can read it.
 */
public final class AtlantisLevelStems {

    private static final String FILE_NAME = "level_stems.json";
    private static final String LEVEL_STEMS = "level_stems";
    private static final Set<ResourceKey<LevelStem>> VANILLA = Set.of(LevelStem.OVERWORLD, LevelStem.NETHER, LevelStem.END);
    private static final AtomicReference<State> STATE = new AtomicReference<>(new State(Set.of(), Set.of()));

    /**
     * Prevents instantiation.
     */
    private AtlantisLevelStems() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Replaces the keys of the last load with the level stem keys that listeners registered through the payload, if
     * the payload is for the level stem registry. Payloads of other registries change nothing. The saved keys of the
     * open world stay. {@code MixinRegistryDataLoader} calls this after each emit of {@link UEvent#REGISTRY_INJECT}.
     *
     * @param payload the payload of the registry that loaded
     */
    @SuppressWarnings("unchecked")
    public static void recordLoad(RegistryInjectEventPayload payload) {
        if (!payload.isForRegistry(Registries.LEVEL_STEM)) {
            return;
        }

        var stems = new HashSet<ResourceKey<LevelStem>>();
        for (var key : payload.registeredKeys()) {
            if (key.isFor(Registries.LEVEL_STEM)) {
                stems.add((ResourceKey<LevelStem>) key);
            }
        }

        var loaded = Set.copyOf(stems);
        STATE.updateAndGet(state -> new State(loaded, state.saved()));
    }

    /**
     * Reads the saved level stems of a world and makes them the saved keys. A missing file means no saved keys; a file
     * that cannot be read is logged and means no saved keys.
     *
     * @param worldFolder the folder of the world
     */
    public static void openWorld(Path worldFolder) {
        var saved = AtlantisLevelStems.read(worldFolder);
        STATE.updateAndGet(state -> new State(state.loaded(), saved));
    }

    /**
     * Clears the saved keys, for a new world that has no saved level stems.
     */
    public static void openNewWorld() {
        STATE.updateAndGet(state -> new State(state.loaded(), Set.of()));
    }

    /**
     * Gets the file of the saved level stems of a world.
     *
     * @param worldFolder the folder of the world
     * @return the file {@code world/atlantis/level_stems.json}
     */
    public static Path file(Path worldFolder) {
        return WorldFiles.folder(worldFolder).resolve(FILE_NAME);
    }

    /**
     * Gets the keys that Atlantis keeps stable.
     *
     * @return the keys of the last load and the saved keys of the open world, as an immutable set
     */
    public static Set<ResourceKey<LevelStem>> keys() {
        return STATE.get().all();
    }

    /**
     * Checks if Atlantis keeps a level stem stable.
     *
     * @param key the key of the level stem
     * @return {@code true} if the last load registered the key or the open world saved it
     */
    public static boolean contains(ResourceKey<LevelStem> key) {
        return AtlantisLevelStems.keys().contains(key);
    }

    /**
     * Gives the lifecycle of a level stem in the baked dimensions of a world.
     *
     * @param key the key of the level stem
     * @param vanilla the lifecycle that vanilla gives the level stem
     * @return {@link Lifecycle#stable()} for a recorded level stem, else the lifecycle of vanilla
     */
    public static Lifecycle stability(ResourceKey<LevelStem> key, Lifecycle vanilla) {
        return AtlantisLevelStems.contains(key) ? Lifecycle.stable() : vanilla;
    }

    /**
     * Gives the number of level stems that the vanilla count check of the baked dimensions must see. The baked
     * dimensions hold each key of the level stem registry and of the saved dimensions once, and vanilla compares their
     * count with the number of vanilla level stems. This count leaves out the recorded level stems, but not the
     * vanilla ones, which still count as vanilla level stems.
     *
     * @param count the number of level stems in the baked dimensions
     * @param registryKeys the keys of the level stem registry
     * @param savedKeys the keys of the saved dimensions
     * @return the count without the recorded level stems
     */
    public static int vanillaCount(int count, Collection<ResourceKey<LevelStem>> registryKeys, Collection<ResourceKey<LevelStem>> savedKeys) {
        var baked = new HashSet<>(registryKeys);
        baked.addAll(savedKeys);
        baked.retainAll(AtlantisLevelStems.keys());
        baked.removeAll(VANILLA);

        return count - baked.size();
    }

    /**
     * Adds the recorded keys that the world of the server holds to the saved level stems of the world. Atlantis calls
     * this when the server starts.
     *
     * @param server the server that starts
     */
    public static void save(MinecraftServer server) {
        var worldStems = server.registryAccess().registryOrThrow(Registries.LEVEL_STEM).registryKeySet();
        AtlantisLevelStems.save(server.getWorldPath(LevelResource.ROOT), worldStems);
    }

    /**
     * Adds the recorded keys that the world holds to the saved level stems of the world. Keys that the file holds stay.
     * The file is written to a temporary file, synced to the disk and moved into place, and only if it changes. A
     * failure is logged.
     *
     * @param worldFolder the folder of the world
     * @param worldStems the keys of the level stems of the world
     */
    public static void save(Path worldFolder, Collection<ResourceKey<LevelStem>> worldStems) {
        var saved = AtlantisLevelStems.read(worldFolder);
        var stems = new HashSet<>(worldStems);
        stems.retainAll(AtlantisLevelStems.keys());
        stems.addAll(saved);
        if (stems.equals(saved)) {
            return;
        }

        var locations = new TreeSet<String>();
        stems.forEach(key -> locations.add(key.location().toString()));
        var array = new JsonArray();
        locations.forEach(array::add);
        var root = new JsonObject();
        root.add(LEVEL_STEMS, array);

        WorldFiles.write(AtlantisLevelStems.file(worldFolder), root.toString(), StandardOpenOption.WRITE, StandardOpenOption.SYNC);
    }

    /**
     * Reads the saved level stems of a world.
     *
     * @param worldFolder the folder of the world
     * @return the keys, empty if the file is missing or cannot be read
     */
    private static Set<ResourceKey<LevelStem>> read(Path worldFolder) {
        var file = AtlantisLevelStems.file(worldFolder);
        if (!Files.exists(file)) {
            return Set.of();
        }

        try {
            var keys = new HashSet<ResourceKey<LevelStem>>();
            var root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            for (var element : root.getAsJsonArray(LEVEL_STEMS)) {
                keys.add(ResourceKey.create(Registries.LEVEL_STEM, ResourceLocation.parse(element.getAsString())));
            }

            return Set.copyOf(keys);
        } catch (IOException | RuntimeException e) {
            AtlantisLogger.error("Failed to read " + file, e);
            return Set.of();
        }
    }

    /**
     * Holds the keys of the last load and the saved keys of the open world.
     *
     * @param loaded the keys that the last load of the level stem registry registered
     * @param saved the saved keys of the open world
     * @param all both sets in one
     */
    private record State(Set<ResourceKey<LevelStem>> loaded, Set<ResourceKey<LevelStem>> saved, Set<ResourceKey<LevelStem>> all) {

        /**
         * Creates the state and joins both sets.
         *
         * @param loaded the keys that the last load of the level stem registry registered
         * @param saved the saved keys of the open world
         */
        private State(Set<ResourceKey<LevelStem>> loaded, Set<ResourceKey<LevelStem>> saved) {
            this(loaded, saved, AtlantisLevelStems.join(loaded, saved));
        }
    }

    /**
     * Joins two sets of keys.
     *
     * @param first the first set
     * @param second the second set
     * @return an immutable set with the keys of both
     */
    private static Set<ResourceKey<LevelStem>> join(Set<ResourceKey<LevelStem>> first, Set<ResourceKey<LevelStem>> second) {
        var all = new HashSet<>(first);
        all.addAll(second);

        return Set.copyOf(all);
    }
}
