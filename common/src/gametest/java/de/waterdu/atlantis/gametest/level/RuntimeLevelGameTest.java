package de.waterdu.atlantis.gametest.level;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.AtlantisGameTests;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestLevels;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.level.DimensionTypeDeclarations;
import de.waterdu.atlantis.level.level.impl.AtlantisChunkGenerator;
import de.waterdu.atlantis.level.runtime.MemoryLevels;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.level.runtime.RuntimeLevel;
import de.waterdu.atlantis.level.runtime.RuntimeLevelException;
import de.waterdu.atlantis.level.runtime.RuntimeLevelState;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.level.runtime.spec.CopyOptions;
import de.waterdu.atlantis.level.runtime.spec.RemoveOptions;
import de.waterdu.atlantis.level.runtime.spec.RuntimeLevelSpec;
import de.waterdu.atlantis.level.runtime.spec.StorageMode;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mixin.registry.MixinMappedRegistry;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ServerboundConfigurationAcknowledgedPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Tests {@link RuntimeLevels} on a running server. Every test uses its own level key.
 */
public final class RuntimeLevelGameTest {

    private static final String BATCH = "atlantis_runtime_levels";
    /**
     * The files are made on another thread, and a GameTest server ticks as fast as it can, so a few hundred ticks can be
     * over before a slow disk answers.
     */
    private static final int TIMEOUT = 100000;

    /**
     * Prevents instantiation.
     */
    private RuntimeLevelGameTest() {}

    /**
     * Creates a spec builder for a superflat level with a unique key.
     *
     * @param name a short name for the key
     * @return the builder
     */
    static RuntimeLevelSpec.Builder spec(String name) {
        return RuntimeLevelSpec.builder(AtlantisGameTests.NAMESPACE, "rt_" + name + "_" + UUID.randomUUID().toString().substring(0, 8))
                .generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:stone");
    }

    /**
     * Gets the result of a future that completed normally.
     *
     * @param helper the helper of the running test
     * @param future the future
     * @param <T> the type of the result
     * @return the result
     */
    static <T> T result(GameTestHelper helper, CompletableFuture<T> future) {
        helper.assertTrue(future.isDone(), "future not done");
        helper.assertFalse(future.isCompletedExceptionally(), "future failed: " + future.handle((value, error) -> String.valueOf(error)).join());

        return future.join();
    }

    /**
     * Gets the reason of a future that failed with a {@link RuntimeLevelException}.
     *
     * @param helper the helper of the running test
     * @param future the future
     * @return the reason
     */
    static RuntimeLevelException.Reason failure(GameTestHelper helper, CompletableFuture<?> future) {
        helper.assertTrue(future.isDone(), "future not done");
        helper.assertTrue(future.isCompletedExceptionally(), "future did not fail");
        var error = future.handle((value, e) -> e).join();
        var cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        helper.assertTrue(cause instanceof RuntimeLevelException, "failed with " + cause);

        return ((RuntimeLevelException) cause).reason();
    }

    /**
     * Deletes a folder that a test created.
     *
     * @param root the folder
     */
    static void delete(Path root) {
        if (!Files.exists(root)) {
            return;
        }

        try (var walk = Files.walk(root)) {
            for (var path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Checks that a transient level is added to the server with its folder under the temporary root, and that its
     * removal takes it out of the server and deletes the folder.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void createsAndRemovesATransientLevel(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = spec("transient").build();
        var created = RuntimeLevels.create(spec);
        var removed = new AtomicReference<CompletableFuture<Void>>();
        var directory = new AtomicReference<Path>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var runtime = result(helper, created);
                    helper.assertTrue(runtime.state() == RuntimeLevelState.LIVE, "state " + runtime.state());
                    var level = server.getLevel(spec.key());
                    helper.assertTrue(level != null && level == runtime.level(), "level not in the server");
                    helper.assertTrue(RuntimeLevels.isRuntime(spec.key()), "not a runtime level");
                    helper.assertTrue(level.getBlockState(new BlockPos(0, -62, 0)).is(Blocks.STONE), "superflat layer missing");
                    directory.set(runtime.directory());
                    helper.assertTrue(directory.get().toString().contains("transient"), "folder not temporary: " + directory.get());
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());
                    helper.assertTrue(server.getLevel(spec.key()) == null, "level still in the server");
                    helper.assertFalse(RuntimeLevels.isRuntime(spec.key()), "still a runtime level");
                })
                .thenWaitUntil(() -> helper.assertFalse(Files.exists(directory.get()), "folder not deleted"))
                .thenSucceed();
    }

    /**
     * Checks that players in a removed level are moved to the world spawn.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void removalMovesPlayersToTheSpawn(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = spec("evacuate").build();
        var created = RuntimeLevels.create(spec);
        var player = GameTestPlayers.mock(helper);
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var level = result(helper, created).level();
                    player.teleportTo(level, 0.5, -59, 0.5, 0, 0);
                    helper.assertTrue(player.level() == level, "player did not enter the level");
                    player.setRespawnPosition(spec.key(), new BlockPos(0, -59, 0), 0, true, false);
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());
                    helper.assertTrue(player.level() == server.overworld(), "player is in " + player.level().dimension().location());
                    var spawn = server.overworld().getSharedSpawnPos();
                    helper.assertTrue(player.blockPosition().distManhattan(new BlockPos(spawn.getX(), player.blockPosition().getY(), spawn.getZ())) < 64, "player is not near the spawn: " + player.blockPosition());
                    helper.assertTrue(player.getRespawnDimension() == Level.OVERWORLD && player.getRespawnPosition() == null, "respawn point not cleared");
                    GameTestPlayers.logOut(player);
                })
                .thenSucceed();
    }

    /**
     * Checks that a second creation with a key that is in use fails, and that a vanilla level key is refused.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void refusesKeysThatAreInUse(GameTestHelper helper) {
        var spec = spec("duplicate").build();
        var first = RuntimeLevels.create(spec);
        var second = RuntimeLevels.create(spec);
        var vanilla = RuntimeLevels.create(RuntimeLevelSpec.builder(Level.NETHER).generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR).build());
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(first.isDone() && second.isDone() && vanilla.isDone(), "not done"))
                .thenExecute(() -> {
                    result(helper, first);
                    helper.assertTrue(failure(helper, second) == RuntimeLevelException.Reason.BUSY, "second creation did not fail as busy");
                    helper.assertTrue(failure(helper, vanilla) == RuntimeLevelException.Reason.KEY_IN_USE, "vanilla key not refused");
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> result(helper, removed.get()))
                .thenSucceed();
    }

    /**
     * Checks that removing a vanilla level is refused.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void refusesToRemoveOtherLevels(GameTestHelper helper) {
        var removed = RuntimeLevels.remove(Level.NETHER);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(removed.isDone(), "not done"))
                .thenExecute(() -> {
                    helper.assertTrue(failure(helper, removed) == RuntimeLevelException.Reason.NOT_RUNTIME, "removal not refused");
                    helper.assertTrue(helper.getLevel().getServer().getLevel(Level.NETHER) != null, "the nether is gone");
                })
                .thenSucceed();
    }

    /**
     * Checks that a failing generator, an unknown generator and an unknown dimension type fail before anything
     * changes, and that a persistent level with a generator function is refused.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void refusesSpecsThatAreNotValid(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var throwing = spec("throwing").generator(registries -> {
            throw new IllegalStateException("broken generator");
        }).build();
        var unknownGenerator = spec("unknown_generator").generator(ResourceLocation.fromNamespaceAndPath("atlantis_gametest", "missing")).build();
        var unknownType = spec("unknown_type").dimensionType(ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("atlantis_gametest", "missing"))).build();
        var persistentFunction = spec("persistent_function").generator(registries -> null).storage(StorageMode.PERSISTENT).build();
        var memory = spec("memory").storage(StorageMode.MEMORY).build();
        var futures = new CompletableFuture<?>[] {
                RuntimeLevels.create(throwing), RuntimeLevels.create(unknownGenerator), RuntimeLevels.create(unknownType), RuntimeLevels.create(persistentFunction), RuntimeLevels.create(memory)
        };

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(CompletableFuture.allOf(futures).isDone(), "not done"))
                .thenExecute(() -> {
                    helper.assertTrue(failure(helper, futures[0]) == RuntimeLevelException.Reason.GENERATOR_FAILED, "throwing generator");
                    helper.assertTrue(failure(helper, futures[1]) == RuntimeLevelException.Reason.UNKNOWN_GENERATOR, "unknown generator");
                    helper.assertTrue(failure(helper, futures[2]) == RuntimeLevelException.Reason.UNKNOWN_DIMENSION_TYPE, "unknown dimension type");
                    helper.assertTrue(failure(helper, futures[3]) == RuntimeLevelException.Reason.NOT_SERIALIZABLE, "persistent function");
                    helper.assertTrue(failure(helper, futures[4]) == RuntimeLevelException.Reason.INVALID_SPEC, "memory without a border");

                    for (var spec : new RuntimeLevelSpec[] {throwing, unknownGenerator, unknownType, persistentFunction, memory}) {
                        helper.assertTrue(server.getLevel(spec.key()) == null, spec.key() + " was added");
                        helper.assertFalse(RuntimeLevels.isRuntime(spec.key()), spec.key() + " is still recorded");
                    }
                })
                .thenSucceed();
    }

    /**
     * Checks that a structure grid level places its structure in a grid chunk, and that an offset of 0 is refused.
     * The GameTest world does not generate structures, so the test calls the structure step of the generator itself.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aStructureGridPlacesItsStructure(GameTestHelper helper) {
        var spec = RuntimeLevelSpec.builder(AtlantisGameTests.NAMESPACE, "rt_grid_" + UUID.randomUUID().toString().substring(0, 8))
                .generator(AtlantisLevelRegistry.VOID_STRUCTURE_GRID_CHUNK_GENERATOR, "4", "minecraft:igloo").build();
        var zero = RuntimeLevelSpec.builder(AtlantisGameTests.NAMESPACE, "rt_grid_zero_" + UUID.randomUUID().toString().substring(0, 8))
                .generator(AtlantisLevelRegistry.VOID_STRUCTURE_GRID_CHUNK_GENERATOR, "0", "minecraft:igloo").build();
        var created = RuntimeLevels.create(spec);
        var refused = RuntimeLevels.create(zero);
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone() && refused.isDone(), "not done"))
                .thenExecute(() -> {
                    helper.assertTrue(failure(helper, refused) == RuntimeLevelException.Reason.GENERATOR_FAILED, "offset 0 not refused");
                    var level = result(helper, created).level();
                    var igloo = level.registryAccess().registryOrThrow(Registries.STRUCTURE).get(ResourceLocation.withDefaultNamespace("igloo"));
                    var chunk = level.getChunk(0, 0);
                    var chunks = level.getChunkSource();
                    chunks.getGenerator().createStructures(level.registryAccess(), chunks.getGeneratorState(), level.structureManager(), chunk, level.getStructureManager());
                    var start = chunk.getStartForStructure(igloo);
                    helper.assertTrue(start != null && start.isValid(), "no igloo start in the grid chunk");
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenSucceed();
    }

    /**
     * Checks that a level key or a copy source with a {@code ..} part is refused, so that no folder outside the
     * dimensions folder is used.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void refusesKeysThatLeaveTheirFolder(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var escaping = RuntimeLevelSpec.builder(AtlantisGameTests.NAMESPACE, "rt_escape/../../..").generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR).storage(StorageMode.PERSISTENT).build();
        var escapingSource = spec("escaping_source").copyOf(ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "../.."))).build();
        var key = RuntimeLevels.create(escaping);
        var source = RuntimeLevels.create(escapingSource);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(key.isDone() && source.isDone(), "not done"))
                .thenExecute(() -> {
                    helper.assertTrue(failure(helper, key) == RuntimeLevelException.Reason.INVALID_SPEC, "key with .. not refused");
                    helper.assertTrue(failure(helper, source) == RuntimeLevelException.Reason.INVALID_SPEC, "copy source with .. not refused");
                    helper.assertTrue(server.getLevel(escaping.key()) == null, "level with .. was added");
                })
                .thenSucceed();
    }

    /**
     * Checks that a persistent level writes to the dimension folder of the world and keeps its files after removal.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void persistentLevelKeepsItsFiles(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = spec("persistent").storage(StorageMode.PERSISTENT).build();
        var created = RuntimeLevels.create(spec);
        var removed = new AtomicReference<CompletableFuture<Void>>();
        var directory = new AtomicReference<Path>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var runtime = result(helper, created);
                    directory.set(runtime.directory());
                    helper.assertTrue(directory.get().equals(server.storageSource.getDimensionPath(spec.key())), "not the dimension folder: " + directory.get());
                    runtime.level().setBlockAndUpdate(new BlockPos(1, -59, 1), Blocks.GOLD_BLOCK.defaultBlockState());
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());
                    helper.assertTrue(Files.isDirectory(directory.get().resolve("region")), "region folder missing");
                    delete(directory.get());
                })
                .thenSucceed();
    }

    /**
     * Checks that a player who logged out in a runtime level that was then removed logs in at the world spawn.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void playerFromARemovedLevelLogsInAtTheSpawn(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = spec("login").build();
        var created = RuntimeLevels.create(spec);
        var player = GameTestPlayers.mock(helper);
        var profile = player.getGameProfile();
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var level = result(helper, created).level();
                    player.teleportTo(level, 100.5, -59, 100.5, 0, 0);
                    GameTestPlayers.logOut(player);
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());
                    var again = GameTestPlayers.mock(helper, profile);
                    helper.assertTrue(again.level() == server.overworld(), "player logged in to " + again.level().dimension().location());
                    var spawn = server.overworld().getSharedSpawnPos();
                    helper.assertTrue(Math.abs(again.getX() - spawn.getX()) < 64 && Math.abs(again.getZ() - spawn.getZ()) < 64, "player is not near the spawn: " + again.blockPosition());
                    GameTestPlayers.logOut(again);
                })
                .thenSucceed();
    }

    /**
     * Checks that a player who tries to enter a level that drains is sent to the world spawn, and that another entity
     * stays where it is. The attempt runs right after the start of the removal, before the level can close, because the
     * tasks between two ticks run in their order.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void refusesEntryWhileDraining(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = spec("guard").build();
        var created = RuntimeLevels.create(spec);
        var player = GameTestPlayers.mock(helper);
        var pig = helper.spawn(EntityType.PIG, new BlockPos(1, 2, 1));
        var removed = new AtomicReference<CompletableFuture<Void>>();
        var tried = new AtomicReference<RuntimeLevelState>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var level = result(helper, created);
                    var serverLevel = level.level();
                    for (int x = -3; x <= 3; x++) {
                        for (int z = -3; z <= 3; z++) {
                            serverLevel.getChunk(x, z);
                        }
                    }

                    removed.set(RuntimeLevels.remove(spec.key()));
                    server.tell(new TickTask(server.getTickCount(), () -> {
                        player.teleportTo(serverLevel, 0.5, -59, 0.5, 0, 0);
                        pig.changeDimension(new DimensionTransition(serverLevel, new Vec3(0.5, -59, 0.5), Vec3.ZERO, 0, 0, DimensionTransition.DO_NOTHING));
                        tried.set(level.state());
                    }));
                })
                .thenWaitUntil(() -> helper.assertTrue(tried.get() != null, "no attempt to enter the level"))
                .thenExecute(() -> {
                    helper.assertTrue(tried.get() == RuntimeLevelState.DRAINING || tried.get() == RuntimeLevelState.REMOVING, "the level was " + tried.get() + " at the attempt");
                    helper.assertTrue(player.level() == server.overworld(), "player entered a level that is being removed");
                    helper.assertTrue(pig.isAlive() && !pig.isRemoved() && pig.level() == helper.getLevel(), "the entity did not stay in its level");
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());
                    GameTestPlayers.logOut(player);
                })
                .thenSucceed();
    }

    /**
     * Reads the stored definitions of persistent levels from the store of the world.
     *
     * @param helper the helper of the running test
     * @return the JSON object of the definitions, by level id
     */
    static JsonObject definitions(GameTestHelper helper) {
        var file = helper.getLevel().getServer().getWorldPath(LevelResource.ROOT).resolve(RuntimeLevels.WORLD_FOLDER).resolve("runtime_levels.json");
        try {
            var root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            return root.has("persistent") ? root.getAsJsonObject("persistent") : new JsonObject();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Checks that a level is removed by itself when its time runs out. The GameTest server runs ticks as fast as it
     * can, so the expiry is short.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void expiredLevelIsRemoved(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = spec("expiry").expireAfter(Duration.ofMillis(100)).build();
        var created = RuntimeLevels.create(spec);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var runtime = result(helper, created);
                    helper.assertTrue(runtime.expiresAt() != null, "no expiry");
                })
                .thenWaitUntil(() -> helper.assertTrue(server.getLevel(spec.key()) == null && !RuntimeLevels.isRuntime(spec.key()), "level did not expire"))
                .thenSucceed();
    }

    /**
     * Checks that a persistent level is stored while it is live, that its removal forgets it, and that a removal
     * with deleted files moves its folder to the trash, which the purge empties.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void removalWithDeletedFilesMovesThemToTheTrash(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = spec("trash").storage(StorageMode.PERSISTENT).build();
        var id = spec.key().location().toString();
        var created = RuntimeLevels.create(spec);
        var removed = new AtomicReference<CompletableFuture<Void>>();
        var purged = new AtomicReference<CompletableFuture<Integer>>();
        var directory = new AtomicReference<Path>();
        var trash = server.getWorldPath(LevelResource.ROOT).resolve(RuntimeLevels.WORLD_FOLDER).resolve("trash").resolve(spec.key().location().getNamespace());

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var runtime = result(helper, created);
                    directory.set(runtime.directory());
                    helper.assertTrue(definitions(helper).has(id), "definition not stored");
                    runtime.level().setBlockAndUpdate(new BlockPos(1, -59, 1), Blocks.GOLD_BLOCK.defaultBlockState());
                    removed.set(RuntimeLevels.remove(spec.key(), RemoveOptions.deletingFiles()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());
                    helper.assertFalse(definitions(helper).has(id), "definition still stored");
                })
                .thenWaitUntil(() -> {
                    helper.assertFalse(Files.exists(directory.get()), "folder not moved");

                    try (var entries = Files.list(trash)) {
                        helper.assertTrue(entries.anyMatch(path -> path.getFileName().toString().startsWith(spec.key().location().getPath() + "-")), "folder not in the trash");
                    } catch (IOException e) {
                        throw new IllegalStateException(e);
                    }
                })
                .thenExecute(() -> purged.set(RuntimeLevels.purgeTrash()))
                .thenWaitUntil(() -> helper.assertTrue(purged.get() != null && purged.get().isDone(), "not purged"))
                .thenExecute(() -> {
                    helper.assertTrue(result(helper, purged.get()) >= 1, "nothing purged");
                    helper.assertFalse(Files.exists(trash), "trash not empty");
                })
                .thenSucceed();
    }

    /**
     * Creates a runtime level as if an addon called {@link RuntimeLevels#create}.
     *
     * @param addonId the ID of the addon
     * @param spec the spec
     * @return the future of the creation
     */
    static CompletableFuture<RuntimeLevel> createAs(String addonId, RuntimeLevelSpec spec) {
        return AddonOwnership.runAs(addonId, () -> RuntimeLevels.create(spec));
    }

    /**
     * Tears down the context of an addon on the server thread between two ticks, as Trident does, and records whether
     * the level was gone when the teardown returned.
     *
     * @param helper the helper of the running test
     * @param addonId the ID of the addon
     * @param key the key of the level
     * @param goneAfterTeardown receives {@code true} if the level was gone when the teardown returned
     */
    static void teardownBetweenTicks(GameTestHelper helper, String addonId, ResourceKey<Level> key, AtomicReference<Boolean> goneAfterTeardown) {
        var server = helper.getLevel().getServer();
        server.tell(new TickTask(server.getTickCount(), () -> {
            var detached = AddonContext.detach(addonId);
            if (detached != null) {
                detached.teardown();
            }

            goneAfterTeardown.set(server.getLevel(key) == null && !RuntimeLevels.isRuntime(key));
        }));
    }

    /**
     * Creates the chunk generator of a level from a class that the test registers as a class of an addon.
     */
    public static final class AddonGenerator implements Function<RegistryAccess, ChunkGenerator> {

        /**
         * Creates a void superflat generator.
         *
         * @param registries the registries of the server
         * @return the chunk generator
         */
        @Override
        public ChunkGenerator apply(RegistryAccess registries) {
            var biome = registries.registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.THE_VOID);
            return new AtlantisChunkGenerator(new FlatLevelGeneratorSettings(Optional.empty(), biome, List.of()));
        }
    }

    /**
     * Checks that a level that an addon created is owned by the addon and is removed before the teardown of the addon
     * returns, so that a reinit can create it again at once.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void tiedLevelIsRemovedWithItsAddon(GameTestHelper helper) {
        var addonId = "rt_addon_" + UUID.randomUUID().toString().substring(0, 8);
        var spec = spec("tied").build();
        var created = createAs(addonId, spec);
        var player = GameTestPlayers.mock(helper);
        var gone = new AtomicReference<Boolean>();
        var again = new AtomicReference<CompletableFuture<RuntimeLevel>>();
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var runtime = result(helper, created);
                    helper.assertValueEqual(runtime.owner(), addonId, "owner");
                    helper.assertValueEqual(runtime.addonOwner(), addonId, "Addon owner");
                    player.teleportTo(runtime.level(), 0.5, -59, 0.5, 0, 0);
                    teardownBetweenTicks(helper, addonId, spec.key(), gone);
                })
                .thenWaitUntil(() -> helper.assertTrue(gone.get() != null, "teardown did not run"))
                .thenExecute(() -> {
                    helper.assertTrue(gone.get(), "level was still there when the teardown returned");
                    helper.assertTrue(player.level() == helper.getLevel().getServer().overworld(), "player not moved out");
                    again.set(createAs(addonId, spec));
                })
                .thenWaitUntil(() -> helper.assertTrue(again.get() != null && again.get().isDone(), "not created again"))
                .thenExecute(() -> {
                    result(helper, again.get());
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());

                    var detached = AddonContext.detach(addonId);
                    if (detached != null) {
                        detached.teardown();
                    }

                    GameTestPlayers.logOut(player);
                })
                .thenSucceed();
    }

    /**
     * Checks that an untied level stays when its addon is torn down, and that it marks the addon to need a restart
     * because its generator comes from a class of the addon.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void untiedLevelWithAddonClassesNeedsARestart(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var addonId = "rt_addon_" + UUID.randomUUID().toString().substring(0, 8);
        AddonOwnership.register(addonId, List.of(AddonGenerator.class.getName()));
        var spec = spec("untied").generator(new AddonGenerator()).tiedToOwner(false).build();
        var created = createAs(addonId, spec);
        var gone = new AtomicReference<Boolean>();
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    result(helper, created);
                    helper.assertTrue(AddonRegistries.restartRequiredReason(addonId) != null, "Addon not marked to need a restart");
                    teardownBetweenTicks(helper, addonId, spec.key(), gone);
                })
                .thenWaitUntil(() -> helper.assertTrue(gone.get() != null, "teardown did not run"))
                .thenExecute(() -> {
                    helper.assertFalse(gone.get(), "untied level was removed with its addon");
                    helper.assertTrue(server.getLevel(spec.key()) != null, "untied level is gone");
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());
                    AddonOwnership.unregister(addonId);
                })
                .thenSucceed();
    }

    /**
     * Checks that a tied persistent level keeps its files and stored spec when its addon is torn down, is stored to not
     * be created again by Atlantis, and uses its folder again when the addon creates it with the same spec.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void tiedPersistentLevelIsUsedAgainByItsAddon(GameTestHelper helper) {
        var addonId = "rt_addon_" + UUID.randomUUID().toString().substring(0, 8);
        var spec = spec("tied_persistent").storage(StorageMode.PERSISTENT).build();
        var id = spec.key().location().toString();
        var created = createAs(addonId, spec);
        var gone = new AtomicReference<Boolean>();
        var again = new AtomicReference<CompletableFuture<RuntimeLevel>>();
        var removed = new AtomicReference<CompletableFuture<Void>>();
        var directory = new AtomicReference<Path>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var runtime = result(helper, created);
                    directory.set(runtime.directory());
                    helper.assertFalse(definitions(helper).getAsJsonObject(id).get("auto_recreate").getAsBoolean(), "tied level would be created again by Atlantis");
                    runtime.level().setBlockAndUpdate(new BlockPos(3, -59, 3), Blocks.GOLD_BLOCK.defaultBlockState());
                    teardownBetweenTicks(helper, addonId, spec.key(), gone);
                })
                .thenWaitUntil(() -> helper.assertTrue(gone.get() != null, "teardown did not run"))
                .thenExecute(() -> {
                    helper.assertTrue(gone.get(), "level was still there when the teardown returned");
                    helper.assertTrue(definitions(helper).has(id), "stored spec was removed");
                    helper.assertTrue(Files.isDirectory(directory.get().resolve("region")), "files were removed");
                    again.set(createAs(addonId, spec));
                })
                .thenWaitUntil(() -> helper.assertTrue(again.get() != null && again.get().isDone(), "not created again"))
                .thenExecute(() -> {
                    var runtime = result(helper, again.get());
                    helper.assertTrue(runtime.directory().equals(directory.get()), "folder not used again");
                    helper.assertTrue(runtime.level().getBlockState(new BlockPos(3, -59, 3)).is(Blocks.GOLD_BLOCK), "block from before the teardown is missing");
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());
                    helper.assertFalse(definitions(helper).has(id), "stored spec not removed by the requested removal");

                    var detached = AddonContext.detach(addonId);
                    if (detached != null) {
                        detached.teardown();
                    }

                    delete(directory.get());
                })
                .thenSucceed();
    }

    /**
     * Creates a persistent level with a gold block at 1, -59, 1 and removes it with its files kept, so that it can be
     * copied. The sequence continues with the folder of the removed level.
     *
     * @param helper the helper of the running test
     * @param name a short name for the key
     * @param then receives the key and the folder of the removed level
     */
    private static void preparedSource(GameTestHelper helper, String name, BiConsumer<ResourceKey<Level>, Path> then) {
        var spec = spec(name).storage(StorageMode.PERSISTENT).build();
        var created = RuntimeLevels.create(spec);
        var removed = new AtomicReference<CompletableFuture<Void>>();
        var directory = new AtomicReference<Path>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "source not created"))
                .thenExecute(() -> {
                    var runtime = result(helper, created);
                    directory.set(runtime.directory());
                    runtime.level().setBlockAndUpdate(new BlockPos(1, -59, 1), Blocks.GOLD_BLOCK.defaultBlockState());
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "source not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());
                    then.accept(spec.key(), directory.get());
                });
    }

    /**
     * Zips the region, entities and poi folders of a dimension folder into an archive with one top-level folder.
     *
     * @param dimension the dimension folder
     * @param archive the archive to write
     */
    private static void zipDimension(Path dimension, Path archive) {
        try (var out = new ZipOutputStream(Files.newOutputStream(archive)); var walk = Files.walk(dimension)) {
            for (var path : walk.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new ZipEntry("arena/" + dimension.relativize(path).toString().replace('\\', '/')));
                Files.copy(path, out);
                out.closeEntry();
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Checks that a level copied from a removed persistent level has its blocks, and that chunks that the copy does
     * not contain are void.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void copiesALevelThatIsNotLoaded(GameTestHelper helper) {
        preparedSource(helper, "copy_source", (source, sourceDirectory) -> {
            var spec = spec("copy").copyOf(source).build();
            var created = RuntimeLevels.create(spec);
            var removed = new AtomicReference<CompletableFuture<Void>>();
            helper.startSequence()
                    .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "copy not created"))
                    .thenExecute(() -> {
                        var runtime = result(helper, created);
                        var level = runtime.level();
                        helper.assertTrue(level.getBlockState(new BlockPos(1, -59, 1)).is(Blocks.GOLD_BLOCK), "copied block missing");
                        helper.assertTrue(level.getBlockState(new BlockPos(1, -62, 1)).is(Blocks.STONE), "copied floor missing");
                        helper.assertTrue(level.getBlockState(new BlockPos(1600, -62, 1600)).isAir(), "chunk outside the copy is not void");

                        try (var siblings = Files.list(runtime.directory().getParent())) {
                            helper.assertTrue(siblings.noneMatch(path -> path.getFileName().toString().contains(".staging-")), "staging folder next to the level");
                        } catch (IOException e) {
                            throw new IllegalStateException(e);
                        }

                        removed.set(RuntimeLevels.remove(spec.key()));
                    })
                    .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "copy not removed"))
                    .thenExecute(() -> {
                        result(helper, removed.get());
                        delete(sourceDirectory);
                    })
                    .thenSucceed();
        });
    }

    /**
     * Checks that a level copied from an archive has the blocks of the archive, and that an archive whose blocks do
     * not fit the height of the dimension type is refused.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void copiesAnArchive(GameTestHelper helper) {
        preparedSource(helper, "archive_source", (source, sourceDirectory) -> {
            var archive = sourceDirectory.resolveSibling(sourceDirectory.getFileName() + ".zip");
            zipDimension(sourceDirectory, archive);
            var spec = spec("archive").copyOfArchive(archive, null, CopyOptions.defaults()).build();
            var tooLow = spec("archive_nether").copyOfArchive(archive, null, CopyOptions.defaults()).dimensionType("minecraft:the_nether").build();
            var created = RuntimeLevels.create(spec);
            var refused = RuntimeLevels.create(tooLow);
            var removed = new AtomicReference<CompletableFuture<Void>>();
            helper.startSequence()
                    .thenWaitUntil(() -> helper.assertTrue(created.isDone() && refused.isDone(), "not done"))
                    .thenExecute(() -> {
                        var level = result(helper, created).level();
                        helper.assertTrue(level.getBlockState(new BlockPos(1, -59, 1)).is(Blocks.GOLD_BLOCK), "block from the archive missing");
                        helper.assertTrue(failure(helper, refused) == RuntimeLevelException.Reason.HEIGHT_MISMATCH, "height mismatch not refused");
                        helper.assertTrue(helper.getLevel().getServer().getLevel(tooLow.key()) == null, "refused level was added");
                        removed.set(RuntimeLevels.remove(spec.key()));
                    })
                    .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                    .thenExecute(() -> {
                        result(helper, removed.get());
                        delete(sourceDirectory);
                        delete(archive);
                    })
                    .thenSucceed();
        });
    }

    /**
     * Checks that copying a level that does not exist, a missing archive, or a level into itself is refused.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void refusesCopiesThatAreNotValid(GameTestHelper helper) {
        var missing = RuntimeLevels.create(spec("copy_missing").copyOf(ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "does_not_exist"))).build());
        var selfSpec = spec("copy_self");
        var self = RuntimeLevels.create(selfSpec.copyOf(selfSpec.build().key()).build());
        var missingArchive = RuntimeLevels.create(spec("copy_missing_archive").copyOfArchive(Path.of("does-not-exist.zip"), null, CopyOptions.defaults()).build());

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(CompletableFuture.allOf(missing, self, missingArchive).handle((v, e) -> true).isDone(), "not done"))
                .thenExecute(() -> {
                    helper.assertTrue(failure(helper, missing) == RuntimeLevelException.Reason.SOURCE_INVALID, "missing source");
                    helper.assertTrue(failure(helper, self) == RuntimeLevelException.Reason.SOURCE_INVALID, "copy of itself");
                    helper.assertTrue(failure(helper, missingArchive) == RuntimeLevelException.Reason.SOURCE_INVALID, "missing archive");
                })
                .thenSucceed();
    }

    /**
     * Checks that a tied persistent copy uses its own folder again after its addon is torn down and creates it again,
     * without copying, even when the source is gone.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void persistentCopyUsesItsOwnFolderAgain(GameTestHelper helper) {
        preparedSource(helper, "reuse_source", (source, sourceDirectory) -> {
            var addonId = "rt_addon_" + UUID.randomUUID().toString().substring(0, 8);
            var spec = spec("reuse").copyOf(source).storage(StorageMode.PERSISTENT).build();
            var created = createAs(addonId, spec);
            var gone = new AtomicReference<Boolean>();
            var again = new AtomicReference<CompletableFuture<RuntimeLevel>>();
            var removed = new AtomicReference<CompletableFuture<Void>>();
            var directory = new AtomicReference<Path>();
            helper.startSequence()
                    .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "copy not created"))
                    .thenExecute(() -> {
                        var runtime = result(helper, created);
                        directory.set(runtime.directory());
                        runtime.level().setBlockAndUpdate(new BlockPos(2, -59, 2), Blocks.DIAMOND_BLOCK.defaultBlockState());
                        delete(sourceDirectory);
                        teardownBetweenTicks(helper, addonId, spec.key(), gone);
                    })
                    .thenWaitUntil(() -> helper.assertTrue(gone.get() != null, "teardown did not run"))
                    .thenExecute(() -> again.set(createAs(addonId, spec)))
                    .thenWaitUntil(() -> helper.assertTrue(again.get() != null && again.get().isDone(), "not created again"))
                    .thenExecute(() -> {
                        var level = result(helper, again.get()).level();
                        helper.assertTrue(level.getBlockState(new BlockPos(1, -59, 1)).is(Blocks.GOLD_BLOCK), "copied block missing");
                        helper.assertTrue(level.getBlockState(new BlockPos(2, -59, 2)).is(Blocks.DIAMOND_BLOCK), "block placed in the copy missing");
                        removed.set(RuntimeLevels.remove(spec.key()));
                    })
                    .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                    .thenExecute(() -> {
                        result(helper, removed.get());

                        var detached = AddonContext.detach(addonId);
                        if (detached != null) {
                            detached.teardown();
                        }

                        delete(directory.get());
                    })
                    .thenSucceed();
        });
    }

    /**
     * Checks that a copy of a loaded level has the blocks that were placed before the copy, even when they were not
     * saved yet, and not the blocks that were placed after it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void copiesALoadedLevel(GameTestHelper helper) {
        var sourceSpec = spec("live_source").storage(StorageMode.PERSISTENT).build();
        var source = RuntimeLevels.create(sourceSpec);
        var copySpec = spec("live_copy").copyOf(sourceSpec.key()).build();
        var copy = new AtomicReference<CompletableFuture<RuntimeLevel>>();
        var removedCopy = new AtomicReference<CompletableFuture<Void>>();
        var removedSource = new AtomicReference<CompletableFuture<Void>>();
        var sourceDirectory = new AtomicReference<Path>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(source.isDone(), "source not created"))
                .thenExecute(() -> {
                    var runtime = result(helper, source);
                    sourceDirectory.set(runtime.directory());
                    var level = runtime.level();
                    level.setBlockAndUpdate(new BlockPos(1, -59, 1), Blocks.GOLD_BLOCK.defaultBlockState());
                    level.setBlockAndUpdate(new BlockPos(40, -59, 40), Blocks.EMERALD_BLOCK.defaultBlockState());
                    copy.set(RuntimeLevels.create(copySpec));
                })
                .thenWaitUntil(() -> helper.assertTrue(copy.get() != null && copy.get().isDone(), "copy not created"))
                .thenExecute(() -> {
                    var copied = result(helper, copy.get()).level();
                    helper.assertTrue(copied.getBlockState(new BlockPos(1, -59, 1)).is(Blocks.GOLD_BLOCK), "unsaved block of the loaded level missing in the copy");
                    helper.assertTrue(copied.getBlockState(new BlockPos(40, -59, 40)).is(Blocks.EMERALD_BLOCK), "block in another chunk missing in the copy");
                    var original = result(helper, source).level();
                    original.setBlockAndUpdate(new BlockPos(1, -59, 1), Blocks.DIAMOND_BLOCK.defaultBlockState());
                    helper.assertTrue(copied.getBlockState(new BlockPos(1, -59, 1)).is(Blocks.GOLD_BLOCK), "change after the copy reached the copy");
                    helper.assertTrue(original.getBlockState(new BlockPos(1, -59, 1)).is(Blocks.DIAMOND_BLOCK), "source did not keep running");
                    removedCopy.set(RuntimeLevels.remove(copySpec.key()));
                    removedSource.set(RuntimeLevels.remove(sourceSpec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removedCopy.get() != null && removedCopy.get().isDone() && removedSource.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removedCopy.get());
                    result(helper, removedSource.get());
                    delete(sourceDirectory.get());
                })
                .thenSucceed();
    }

    /**
     * Lists the files under a folder that are not the lock of a level.
     *
     * @param root the folder
     * @return the paths of the files, relative to the folder
     */
    private static List<String> filesOtherThanLock(Path root) {
        if (!Files.exists(root)) {
            return List.of();
        }

        try (var walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile).filter(path -> !path.getFileName().toString().equals("session.lock")).map(path -> root.relativize(path).toString()).toList();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Checks that an in-memory level keeps its blocks and entities after its chunks lose their tickets, writes no
     * chunk, entity, POI or saved data files, and deletes its temporary folder when it is removed.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void memoryLevelKeepsItsChunksWithoutFiles(GameTestHelper helper) {
        var spec = spec("memory_level").storage(StorageMode.MEMORY).worldBorder(64).build();
        var created = RuntimeLevels.create(spec);
        var removed = new AtomicReference<CompletableFuture<Void>>();
        var root = new AtomicReference<Path>();
        var pig = new AtomicReference<UUID>();
        var ticks = new AtomicInteger();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var runtime = result(helper, created);
                    var level = runtime.level();
                    root.set(runtime.directory().getParent().getParent().getParent());
                    level.setBlockAndUpdate(new BlockPos(20, -59, 20), Blocks.GOLD_BLOCK.defaultBlockState());
                    var entity = EntityType.PIG.create(level);
                    entity.setPersistenceRequired();
                    entity.moveTo(21.5, -59, 21.5);
                    level.addFreshEntity(entity);
                    pig.set(entity.getUUID());
                })
                .thenWaitUntil(() -> helper.assertTrue(ticks.incrementAndGet() > 60, "waiting for the chunks to lose their tickets"))
                .thenExecute(() -> {
                    var level = result(helper, created).level();
                    helper.assertTrue(level.getEntity(pig.get()) != null, "the pig was lost");
                    helper.assertTrue(MemoryLevels.pinnedChunks(spec.key()) > 0, "no chunk was pinned");
                    helper.assertTrue(level.getBlockState(new BlockPos(20, -59, 20)).is(Blocks.GOLD_BLOCK), "the block was lost");
                    level.save(null, true, false);
                    var files = filesOtherThanLock(root.get());
                    helper.assertTrue(files.isEmpty(), "in-memory level wrote files: " + files);
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());
                    helper.assertTrue(MemoryLevels.pinnedChunks(spec.key()) == 0, "pins not forgotten");
                })
                .thenWaitUntil(() -> helper.assertFalse(Files.exists(root.get()), "temporary folder not deleted"))
                .thenSucceed();
    }

    /**
     * Checks that an in-memory level without a world border, or with a border that does not fit its chunk cap, is
     * refused.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void memoryLevelNeedsABorderThatFitsItsCap(GameTestHelper helper) {
        var noBorder = RuntimeLevels.create(spec("memory_no_border").storage(StorageMode.MEMORY).build());
        var tooBig = RuntimeLevels.create(spec("memory_too_big").storage(StorageMode.MEMORY).worldBorder(100000).chunkCap(100).build());

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(noBorder.isDone() && tooBig.isDone(), "not done"))
                .thenExecute(() -> {
                    helper.assertTrue(failure(helper, noBorder) == RuntimeLevelException.Reason.INVALID_SPEC, "no border");
                    helper.assertTrue(failure(helper, tooBig) == RuntimeLevelException.Reason.INVALID_SPEC, "border too big for the cap");
                })
                .thenSucceed();
    }

    /**
     * Checks that an in-memory copy of a removed level has the blocks of the copy.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void memoryLevelCanBeACopy(GameTestHelper helper) {
        preparedSource(helper, "memory_source", (source, sourceDirectory) -> {
            var spec = spec("memory_copy").copyOf(source).storage(StorageMode.MEMORY).worldBorder(64).build();
            var created = RuntimeLevels.create(spec);
            var removed = new AtomicReference<CompletableFuture<Void>>();
            helper.startSequence()
                    .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "copy not created"))
                    .thenExecute(() -> {
                        var level = result(helper, created).level();
                        helper.assertTrue(level.getBlockState(new BlockPos(1, -59, 1)).is(Blocks.GOLD_BLOCK), "copied block missing");
                        removed.set(RuntimeLevels.remove(spec.key()));
                    })
                    .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "copy not removed"))
                    .thenExecute(() -> {
                        result(helper, removed.get());
                        delete(sourceDirectory);
                    })
                    .thenSucceed();
        });
    }

    /**
     * Checks that an evacuation moves players to the world spawn, keeps the level live and keeps respawn points in
     * it, and that other levels are refused.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void evacuationKeepsTheLevel(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = spec("evacuate_only").build();
        var created = RuntimeLevels.create(spec);
        var player = GameTestPlayers.mock(helper);
        var evacuated = new AtomicReference<CompletableFuture<Integer>>();
        var refused = RuntimeLevels.evacuate(Level.NETHER);
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone() && refused.isDone(), "not done"))
                .thenExecute(() -> {
                    helper.assertTrue(failure(helper, refused) == RuntimeLevelException.Reason.NOT_RUNTIME, "evacuating the nether was not refused");
                    var level = result(helper, created).level();
                    player.teleportTo(level, 0.5, -59, 0.5, 0, 0);
                    player.setRespawnPosition(spec.key(), new BlockPos(0, -59, 0), 0, true, false);
                    evacuated.set(RuntimeLevels.evacuate(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(evacuated.get() != null && evacuated.get().isDone(), "not evacuated"))
                .thenExecute(() -> {
                    helper.assertValueEqual(result(helper, evacuated.get()), 1, "moved players");
                    helper.assertTrue(player.level() == server.overworld(), "player not moved out");
                    helper.assertTrue(player.getRespawnDimension() == spec.key(), "respawn point was cleared");
                    var runtime = RuntimeLevels.get(spec.key());
                    helper.assertTrue(runtime != null && runtime.state() == RuntimeLevelState.LIVE, "level is not live");
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());
                    GameTestPlayers.logOut(player);
                })
                .thenSucceed();
    }

    /**
     * Creates a dimension type for the tests of runtime dimension types, with a height that no other type has.
     *
     * @return the dimension type
     */
    private static DimensionType testDimensionType() {
        return new DimensionType(OptionalLong.of(18000L), false, false, false, false, 1.0, true, false, -32, 288, 288, BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0.25F, new DimensionType.MonsterSettings(false, false, UniformInt.of(0, 7), 0));
    }

    /**
     * Removes an entry from {@code dimension_types.json}, so that a test does not leave it for the next run.
     *
     * @param key the key of the entry
     */
    public static void forgetStoredType(ResourceLocation key) {
        var file = DimensionTypeDeclarations.file();
        try {
            var root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            root.remove(key.toString());
            Files.writeString(file, root.toString());
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Checks that a new dimension type is refused while runtime dimension types are turned off, and that the
     * registry does not change. It runs in its own batch, because the test that turns the setting on must not run at
     * the same time.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH + "_types_off", timeoutTicks = TIMEOUT)
    public static void runtimeDimensionTypeNeedsTheSetting(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var key = ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "rt_type_off_" + UUID.randomUUID().toString().substring(0, 8));
        var settings = Settings.get();
        var previous = settings.isRuntimeDimensionTypesEnabled();
        settings.setRuntimeDimensionTypesEnabled(false);
        var created = RuntimeLevels.create(spec("type_off").newDimensionType(key, testDimensionType()).build());

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not done"))
                .thenExecute(() -> {
                    settings.setRuntimeDimensionTypesEnabled(previous);
                    helper.assertTrue(failure(helper, created) == RuntimeLevelException.Reason.DISABLED, "new type not refused");
                    helper.assertFalse(server.registryAccess().registryOrThrow(Registries.DIMENSION_TYPE).containsKey(key), "the registry changed");
                })
                .thenSucceed();
    }

    /**
     * Checks that a dimension type can be added while the server runs, that the registry is frozen again, that a level
     * can use it, that a player whose client does not have it is kept out and reconfigured, that a respawn into the
     * level is redirected for such a player, and that a player who joined after the type was added can enter.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH + "_types_on", timeoutTicks = TIMEOUT)
    public static void runtimeDimensionTypeReconfiguresPlayers(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var key = ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "rt_type_" + UUID.randomUUID().toString().substring(0, 8));
        var settings = Settings.get();
        var previous = settings.isRuntimeDimensionTypesEnabled();
        var early = GameTestPlayers.mock(helper);
        var respawning = GameTestPlayers.mock(helper);
        var late = new AtomicReference<ServerPlayer>();
        var spec = spec("type").newDimensionType(key, testDimensionType()).build();
        var different = new AtomicReference<CompletableFuture<RuntimeLevel>>();
        var created = new AtomicReference<CompletableFuture<RuntimeLevel>>();
        var removed = new AtomicReference<CompletableFuture<Void>>();
        settings.setRuntimeDimensionTypesEnabled(true);

        helper.startSequence()
                .thenExecute(() -> created.set(RuntimeLevels.create(spec)))
                .thenWaitUntil(() -> helper.assertTrue(created.get().isDone(), "not created"))
                .thenExecute(() -> {
                    var level = result(helper, created.get()).level();
                    var registry = server.registryAccess().registryOrThrow(Registries.DIMENSION_TYPE);
                    helper.assertTrue(registry.containsKey(key), "type not in the registry");
                    helper.assertTrue(((MixinMappedRegistry) registry).atlantis$isFrozen(), "registry not frozen again");
                    helper.assertTrue(level.dimensionTypeRegistration().is(ResourceKey.create(Registries.DIMENSION_TYPE, key)), "level does not use the new type");
                    helper.assertTrue(level.getMinBuildHeight() == -32 && level.getHeight() == 288, "level does not have the height of the new type");
                    helper.assertTrue(definitionsStored(key), "type not stored in dimension_types.json");

                    respawning.setRespawnPosition(spec.key(), new BlockPos(0, -29, 0), 0, true, false);
                    var respawn = respawning.findRespawnPositionAndUseSpawnBlock(false, DimensionTransition.DO_NOTHING);
                    helper.assertTrue(respawn.newLevel() == server.overworld(), "respawn into the unknown type was not redirected");

                    early.teleportTo(level, 0.5, -29, 0.5, 0, 0);
                    helper.assertTrue(early.level() != level, "player without the type entered the level");
                    late.set(GameTestPlayers.mock(helper));
                    GameTestConnections.sent(late.get());
                    late.get().teleportTo(level, 0.5, -29, 0.5, 0, 0);
                    helper.assertTrue(late.get().level() == level, "player who joined after the type was added could not enter");

                    different.set(RuntimeLevels.create(spec("type_different").newDimensionType(key, new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0, true, false, 0, 256, 256, BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0.0F, new DimensionType.MonsterSettings(false, false, ConstantInt.ZERO, 0))).build()));
                })
                .thenWaitUntil(() -> helper.assertTrue(RuntimeDimensionTypes.isReconfiguring(early.getUUID()), "player without the type was not reconfigured"))
                .thenExecute(() -> {
                    var leftMessages = GameTestConnections.sent(late.get()).stream()
                            .filter(ClientboundSystemChatPacket.class::isInstance)
                            .map(packet -> ((ClientboundSystemChatPacket) packet).content().getContents())
                            .filter(contents -> contents instanceof TranslatableContents translatable && translatable.getKey().equals("multiplayer.player.left"))
                            .count();
                    helper.assertTrue(leftMessages == 0, "other players saw the reconfigured player leave the game");
                })
                .thenExecute(() -> {
                    GameTestConnections.sent(early);
                    early.connection.handleConfigurationAcknowledged(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
                    var listener = ((MixinServerCommonPacketListenerImpl) (Object) early.connection).atlantis$getConnection().getPacketListener();
                    helper.assertTrue(listener instanceof ServerConfigurationPacketListenerImpl, "no configuration listener after the acknowledgement");
                    helper.assertTrue(GameTestConnections.sent(early).stream().anyMatch(ClientboundPingPacket.class::isInstance), "no ping after the acknowledgement");
                })
                .thenWaitUntil(() -> helper.assertTrue(different.get().isDone(), "different type not done"))
                .thenExecute(() -> {
                    helper.assertTrue(failure(helper, different.get()) == RuntimeLevelException.Reason.INVALID_SPEC, "different type with the same key not refused");
                    helper.assertTrue(server.getPlayerList().getPlayer(early.getUUID()) == null, "reconfigured player is still in the world");
                    GameTestPlayers.logOut(late.get());
                    GameTestPlayers.logOut(respawning);
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> {
                    result(helper, removed.get());
                    settings.setRuntimeDimensionTypesEnabled(previous);
                    forgetStoredType(key);
                })
                .thenSucceed();
    }

    /**
     * Checks if a dimension type is stored in {@code dimension_types.json} as a runtime type.
     *
     * @param key the key of the dimension type
     * @return {@code true} if it is stored
     */
    private static boolean definitionsStored(ResourceLocation key) {
        try {
            var root = JsonParser.parseString(Files.readString(DimensionTypeDeclarations.file())).getAsJsonObject();
            return root.has(key.toString()) && "runtime".equals(root.getAsJsonObject(key.toString()).get("atlantis:source").getAsString());
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Checks that the dimension types that the test mod declared before the registries loaded, one from code and one
     * from {@code dimension_types.json}, are in the registry with their values, and that a runtime level can use one.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void declaredDimensionTypesExistAtStartup(GameTestHelper helper) {
        var registry = helper.getLevel().getServer().registryAccess().registryOrThrow(Registries.DIMENSION_TYPE);
        var declared = registry.get(GameTestLevels.DECLARED_TYPE);
        var fromFile = registry.get(GameTestLevels.FILE_TYPE);
        helper.assertTrue(declared != null && declared.minY() == -16 && declared.height() == 272, "type declared from code missing or wrong: " + declared);
        helper.assertTrue(fromFile != null && fromFile.minY() == -48 && fromFile.height() == 320, "type from dimension_types.json missing or wrong: " + fromFile);
        var spec = spec("declared_type").dimensionType(GameTestLevels.FILE_TYPE).build();
        var created = RuntimeLevels.create(spec);
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var level = result(helper, created).level();
                    helper.assertTrue(level.getMinBuildHeight() == -48 && level.getHeight() == 320, "level does not have the height of the declared type");
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(removed.get() != null && removed.get().isDone(), "not removed"))
                .thenExecute(() -> result(helper, removed.get()))
                .thenSucceed();
    }
}
