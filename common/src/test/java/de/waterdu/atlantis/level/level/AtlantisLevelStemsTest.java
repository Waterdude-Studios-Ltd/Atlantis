package de.waterdu.atlantis.level.level;

import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.mod.impl.common.event.registry.RegistryInjectEventPayload;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.dimension.LevelStem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link AtlantisLevelStems}: which level stem keys it records from a load of the level stem registry, and the
 * stability rule that the world dimensions use.
 */
@MinecraftBootstrapped
class AtlantisLevelStemsTest {

    private static final ResourceKey<LevelStem> ARENA = stem("atlantis_test", "arena");
    private static final ResourceKey<LevelStem> LOBBY = stem("atlantis_test", "lobby");
    private static final ResourceKey<LevelStem> OTHER = stem("other_mod", "other");

    /**
     * Creates a level stem key.
     *
     * @param namespace the namespace of the key
     * @param path the path of the key
     * @return the key
     */
    private static ResourceKey<LevelStem> stem(String namespace, String path) {
        return ResourceKey.create(Registries.LEVEL_STEM, ResourceLocation.fromNamespaceAndPath(namespace, path));
    }

    /**
     * Simulates one load of a registry: registers each key with an empty level stem through a payload, then gives the
     * payload to {@link AtlantisLevelStems#recordLoad}. The registry does not check the values.
     *
     * @param registryKey the key of the registry that loads
     * @param keys the keys that a listener registers
     */
    @SafeVarargs
    private static void load(ResourceKey<? extends Registry<LevelStem>> registryKey, ResourceKey<LevelStem>... keys) {
        var payload = new RegistryInjectEventPayload(new MappedRegistry<>(registryKey, Lifecycle.stable()), null);
        for (var key : keys) {
            payload.register(key, new LevelStem(null, null));
        }

        AtlantisLevelStems.recordLoad(payload);
    }

    /**
     * Writes the saved level stems file of a world folder.
     *
     * @param world the world folder
     * @param json the content of the file
     * @throws IOException if the file cannot be written
     */
    private static void writeSaved(Path world, String json) throws IOException {
        var file = AtlantisLevelStems.file(world);
        Files.createDirectories(file.getParent());
        Files.writeString(file, json);
    }

    /**
     * Records a load without level stems and a new world, so that each test starts without keys.
     */
    @AfterEach
    void clear() {
        load(Registries.LEVEL_STEM);
        AtlantisLevelStems.openNewWorld();
    }

    /**
     * Checks that the level stems that a load registered through the payload are recorded.
     */
    @Test
    void recordsTheRegisteredStems() {
        load(Registries.LEVEL_STEM, ARENA, LOBBY);

        assertThat(AtlantisLevelStems.keys()).containsExactlyInAnyOrder(ARENA, LOBBY);
        assertThat(AtlantisLevelStems.contains(ARENA)).isTrue();
        assertThat(AtlantisLevelStems.contains(OTHER)).isFalse();
    }

    /**
     * Checks that a file of saved level stems that cannot be read is kept under another name, and is not replaced by
     * the level stems of now.
     *
     * @param world the world folder
     * @throws IOException if the file cannot be written or read
     */
    @Test
    void anUnreadableFileIsKept(@TempDir Path world) throws IOException {
        writeSaved(world, "{\"level_stems\": [\"atlantis_test:lobby\"");
        AtlantisLevelStems.openWorld(world);
        load(Registries.LEVEL_STEM, ARENA);

        AtlantisLevelStems.save(world, List.of(ARENA));

        var file = AtlantisLevelStems.file(world);
        assertThat(file).content().contains("arena");
        try (var files = Files.list(file.getParent())) {
            var broken = files.filter(path -> path.getFileName().toString().startsWith("level_stems.json.broken-")).toList();
            assertThat(broken).hasSize(1);
            assertThat(broken.getFirst()).content().contains("lobby");
        }
    }

    /**
     * Checks that each load of the level stem registry replaces the keys of the load before it, as when a world with
     * Atlantis levels closes and a world without them opens.
     */
    @Test
    void eachLoadReplacesTheKeys() {
        load(Registries.LEVEL_STEM, ARENA, LOBBY);
        load(Registries.LEVEL_STEM, LOBBY);

        assertThat(AtlantisLevelStems.keys()).containsExactly(LOBBY);

        load(Registries.LEVEL_STEM);

        assertThat(AtlantisLevelStems.keys()).isEmpty();
        assertThat(AtlantisLevelStems.contains(LOBBY)).isFalse();
    }

    /**
     * Checks that the load of another registry does not change the keys.
     */
    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void otherRegistriesKeepTheKeys() {
        load(Registries.LEVEL_STEM, ARENA);
        load((ResourceKey) Registries.DIMENSION_TYPE);

        assertThat(AtlantisLevelStems.keys()).containsExactly(ARENA);
    }

    /**
     * Checks that a vanilla level stem key that a listener registered through the payload is recorded and stable, but
     * still counts as one of the vanilla level stems.
     */
    @Test
    void registeredVanillaKeysAreStableAndCounted() {
        load(Registries.LEVEL_STEM, LevelStem.NETHER, ARENA);

        assertThat(AtlantisLevelStems.keys()).containsExactlyInAnyOrder(LevelStem.NETHER, ARENA);
        assertThat(AtlantisLevelStems.stability(LevelStem.NETHER, Lifecycle.experimental())).isSameAs(Lifecycle.stable());
        assertThat(AtlantisLevelStems.stability(LevelStem.END, Lifecycle.experimental())).isSameAs(Lifecycle.experimental());
        assertThat(AtlantisLevelStems.vanillaCount(4, Set.of(LevelStem.OVERWORLD, LevelStem.NETHER, LevelStem.END, ARENA), Set.of())).isEqualTo(3);
    }

    /**
     * Checks that a recorded level stem is stable, and that every other level stem keeps the lifecycle that vanilla
     * gives it.
     */
    @Test
    void stabilityIsStableOnlyForRecordedStems() {
        load(Registries.LEVEL_STEM, ARENA);

        assertThat(AtlantisLevelStems.stability(ARENA, Lifecycle.experimental())).isSameAs(Lifecycle.stable());
        assertThat(AtlantisLevelStems.stability(OTHER, Lifecycle.experimental())).isSameAs(Lifecycle.experimental());
        assertThat(AtlantisLevelStems.stability(LevelStem.OVERWORLD, Lifecycle.stable())).isSameAs(Lifecycle.stable());
        assertThat(AtlantisLevelStems.stability(LevelStem.OVERWORLD, Lifecycle.experimental())).isSameAs(Lifecycle.experimental());
    }

    /**
     * Checks that the count of the level stems leaves out each recorded level stem once, also when both the registry
     * and the saved dimensions hold it, and keeps every other level stem.
     */
    @Test
    void vanillaCountLeavesOutRecordedStems() {
        load(Registries.LEVEL_STEM, ARENA, LOBBY);

        var registryKeys = Set.of(LevelStem.OVERWORLD, LevelStem.NETHER, ARENA);
        var savedKeys = Set.of(LevelStem.OVERWORLD, LevelStem.END, ARENA, LOBBY, OTHER);

        assertThat(AtlantisLevelStems.vanillaCount(6, registryKeys, savedKeys)).isEqualTo(4);
        assertThat(AtlantisLevelStems.vanillaCount(3, Set.of(LevelStem.OVERWORLD, LevelStem.NETHER, LevelStem.END), Set.of())).isEqualTo(3);
    }

    /**
     * Checks that a thread that reads the keys while another thread records loads sees only whole sets: the keys of
     * one load, never a part of them.
     *
     * @throws InterruptedException if the test thread is interrupted
     */
    @Test
    void readersSeeWholeLoads() throws InterruptedException {
        var failure = new AtomicReference<String>();
        var start = new CountDownLatch(1);
        var reader = new Thread(() -> {
            try {
                start.await();
                for (var i = 0; i < 20_000 && failure.get() == null; i++) {
                    var keys = AtlantisLevelStems.keys();
                    if (!keys.isEmpty() && !keys.equals(Set.of(ARENA, LOBBY)) && !keys.equals(Set.of(OTHER))) {
                        failure.set("a reader saw " + keys);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        reader.start();
        var loads = List.<Runnable>of(() -> load(Registries.LEVEL_STEM, ARENA, LOBBY), () -> load(Registries.LEVEL_STEM, OTHER));
        start.countDown();

        for (var i = 0; i < 2_000; i++) {
            loads.get(i % 2).run();
        }

        reader.join();
        assertThat(failure.get()).isNull();
    }

    /**
     * Checks that the saved keys of the world that opens count, also when the load did not register them, and that
     * later loads of the level stem registry keep them, as in the Create World screen of a Re-Create.
     *
     * @param world a world folder
     * @throws IOException if the file cannot be written
     */
    @Test
    void savedKeysOfTheOpenWorldCount(@TempDir Path world) throws IOException {
        writeSaved(world, "{\"level_stems\":[\"atlantis_test:lobby\"]}");

        AtlantisLevelStems.openWorld(world);
        load(Registries.LEVEL_STEM, ARENA);

        assertThat(AtlantisLevelStems.keys()).containsExactlyInAnyOrder(ARENA, LOBBY);
        assertThat(AtlantisLevelStems.stability(LOBBY, Lifecycle.experimental())).isSameAs(Lifecycle.stable());
        assertThat(AtlantisLevelStems.vanillaCount(4, Set.of(LevelStem.OVERWORLD, LevelStem.NETHER, LevelStem.END), Set.of(LevelStem.OVERWORLD, LOBBY))).isEqualTo(3);

        load(Registries.LEVEL_STEM);

        assertThat(AtlantisLevelStems.keys()).containsExactly(LOBBY);
    }

    /**
     * Checks that opening another world replaces the saved keys, and that a new world has none.
     *
     * @param first the folder of the first world
     * @param second the folder of the second world, without a file
     * @throws IOException if the file cannot be written
     */
    @Test
    void anotherWorldReplacesTheSavedKeys(@TempDir Path first, @TempDir Path second) throws IOException {
        writeSaved(first, "{\"level_stems\":[\"atlantis_test:lobby\"]}");

        AtlantisLevelStems.openWorld(first);
        AtlantisLevelStems.openWorld(second);

        assertThat(AtlantisLevelStems.contains(LOBBY)).isFalse();

        AtlantisLevelStems.openWorld(first);
        AtlantisLevelStems.openNewWorld();

        assertThat(AtlantisLevelStems.contains(LOBBY)).isFalse();
    }

    /**
     * Checks that a file that cannot be read counts as a world without saved keys.
     *
     * @param world a world folder
     * @throws IOException if the file cannot be written
     */
    @Test
    void unreadableFileHasNoKeys(@TempDir Path world) throws IOException {
        writeSaved(world, "{ not json");

        AtlantisLevelStems.openWorld(world);

        assertThat(AtlantisLevelStems.keys()).isEmpty();
    }

    /**
     * Checks that saving a world writes the recorded keys that the world holds, keeps the keys of its file, leaves
     * out the keys that the world does not hold, and that the next open reads them.
     *
     * @param world a world folder
     * @throws IOException if the file cannot be written
     */
    @Test
    void saveKeepsEveryKeyTheWorldEverHad(@TempDir Path world) throws IOException {
        writeSaved(world, "{\"level_stems\":[\"atlantis_test:lobby\"]}");
        load(Registries.LEVEL_STEM, ARENA, OTHER, LevelStem.NETHER);

        AtlantisLevelStems.save(world, Set.of(LevelStem.OVERWORLD, LevelStem.NETHER, LevelStem.END, ARENA, LOBBY));
        load(Registries.LEVEL_STEM);
        AtlantisLevelStems.openWorld(world);

        assertThat(AtlantisLevelStems.keys()).containsExactlyInAnyOrder(ARENA, LOBBY, LevelStem.NETHER);
    }

    /**
     * Checks that a trusted level joins the keys of the file, is stable at once and after the next open of the world,
     * and that a later save keeps it.
     *
     * @param world a world folder
     * @throws IOException if the file cannot be written
     */
    @Test
    void aTrustedLevelIsRecorded(@TempDir Path world) throws IOException {
        writeSaved(world, "{\"level_stems\":[\"atlantis_test:lobby\"]}");
        AtlantisLevelStems.openWorld(world);
        var worldStems = Set.of(LevelStem.OVERWORLD, LOBBY, OTHER);

        assertThat(AtlantisLevelStems.trust(world, OTHER, worldStems, Set.of())).isEqualTo(AtlantisLevelStems.Trust.TRUSTED);
        assertThat(AtlantisLevelStems.contains(OTHER)).isTrue();
        assertThat(AtlantisLevelStems.trust(world, OTHER, worldStems, Set.of())).isEqualTo(AtlantisLevelStems.Trust.RECORDED);

        AtlantisLevelStems.save(world, Set.of(LevelStem.OVERWORLD));
        AtlantisLevelStems.openWorld(world);

        assertThat(AtlantisLevelStems.keys()).containsExactlyInAnyOrder(LOBBY, OTHER);
        try (var files = Files.list(AtlantisLevelStems.file(world).getParent())) {
            assertThat(files).containsExactly(AtlantisLevelStems.file(world));
        }
    }

    /**
     * Checks that a level that is not a lost level of the world is refused with its reason, and changes no file.
     *
     * @param world a world folder
     */
    @Test
    void onlyALostLevelIsTrusted(@TempDir Path world) {
        load(Registries.LEVEL_STEM, ARENA);
        var worldStems = Set.of(LevelStem.OVERWORLD, ARENA, OTHER);

        assertThat(AtlantisLevelStems.trust(world, LevelStem.OVERWORLD, worldStems, Set.of())).isEqualTo(AtlantisLevelStems.Trust.VANILLA);
        assertThat(AtlantisLevelStems.trust(world, LOBBY, worldStems, Set.of())).isEqualTo(AtlantisLevelStems.Trust.NOT_SAVED);
        assertThat(AtlantisLevelStems.trust(world, ARENA, worldStems, Set.of(ARENA))).isEqualTo(AtlantisLevelStems.Trust.RECORDED);
        assertThat(AtlantisLevelStems.trust(world, OTHER, worldStems, Set.of(OTHER))).isEqualTo(AtlantisLevelStems.Trust.PROVIDED);
        assertThat(AtlantisLevelStems.file(world)).doesNotExist();
        assertThat(AtlantisLevelStems.contains(OTHER)).isFalse();
    }

    /**
     * Checks that a level is not reported as trusted if its record cannot be written.
     *
     * @param world a world folder
     * @throws IOException if the blocking file cannot be written
     */
    @Test
    void aFailedWriteIsReported(@TempDir Path world) throws IOException {
        Files.writeString(AtlantisLevelStems.file(world).getParent(), "a file in place of the folder");

        assertThat(AtlantisLevelStems.trust(world, OTHER, Set.of(OTHER), Set.of())).isEqualTo(AtlantisLevelStems.Trust.NOT_WRITTEN);
        assertThat(AtlantisLevelStems.contains(OTHER)).isFalse();
    }

    /**
     * Checks that the payload gives every entry of the registry, also one that no listener registered, but no empty
     * entry that a lookup made.
     */
    @Test
    void thePayloadGivesTheEntriesOfDataPacks() {
        var registry = new MappedRegistry<LevelStem>(Registries.LEVEL_STEM, Lifecycle.stable());
        registry.register(OTHER, new LevelStem(null, null), RegistrationInfo.BUILT_IN);
        registry.createRegistrationLookup().getOrThrow(LOBBY);
        var payload = new RegistryInjectEventPayload(registry, null);
        payload.register(ARENA, new LevelStem(null, null));

        assertThat(payload.registryKeys()).isEqualTo(Set.of(OTHER, ARENA));
        assertThat(payload.registeredKeys()).isEqualTo(Set.of(ARENA));
    }

    /**
     * Checks that a trust keeps the saved keys in memory if the file broke after the world opened.
     *
     * @param world a world folder
     * @throws IOException if the file cannot be written
     */
    @Test
    void trustKeepsTheKeysOfAFileThatBroke(@TempDir Path world) throws IOException {
        writeSaved(world, "{\"level_stems\":[\"atlantis_test:lobby\"]}");
        AtlantisLevelStems.openWorld(world);
        writeSaved(world, "{ not json");

        assertThat(AtlantisLevelStems.trust(world, OTHER, Set.of(OTHER), Set.of())).isEqualTo(AtlantisLevelStems.Trust.TRUSTED);

        AtlantisLevelStems.openWorld(world);
        assertThat(AtlantisLevelStems.keys()).containsExactlyInAnyOrder(LOBBY, OTHER);
    }

    /**
     * Checks that a trust and a save wait for the same lock, so that neither loses a key of the other.
     *
     * @param world a world folder
     */
    @Test
    @Timeout(30)
    void trustAndSaveShareOneLock(@TempDir Path world) throws InterruptedException {
        load(Registries.LEVEL_STEM, ARENA);
        var trust = new Thread(() -> AtlantisLevelStems.trust(world, OTHER, List.of(OTHER), Set.of()));
        var save = new Thread(() -> AtlantisLevelStems.save(world, List.of(ARENA)));

        synchronized (AtlantisLevelStems.class) {
            for (var thread : List.of(trust, save)) {
                thread.start();
                assertThat(waitsForThisThread(thread)).isTrue();
            }
        }

        trust.join();
        save.join();
        AtlantisLevelStems.openWorld(world);
        assertThat(AtlantisLevelStems.keys()).containsExactlyInAnyOrder(ARENA, OTHER);
    }

    /**
     * Waits until a thread needs a lock that the calling thread holds, or ends.
     *
     * @param thread the thread
     * @return {@code true} if the thread waits for the lock, {@code false} if it ended without it
     */
    private static boolean waitsForThisThread(Thread thread) throws InterruptedException {
        while (thread.isAlive()) {
            var info = ManagementFactory.getThreadMXBean().getThreadInfo(thread.threadId());
            if (info != null && info.getLockOwnerId() == Thread.currentThread().threadId()) {
                return true;
            }

            Thread.sleep(1L);
        }

        return false;
    }
}
