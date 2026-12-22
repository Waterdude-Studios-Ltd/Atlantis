package de.waterdu.atlantis.gametest.level;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.AtlantisGameTests;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.runtime.RemoveOptions;
import de.waterdu.atlantis.level.runtime.RemoveReason;
import de.waterdu.atlantis.level.runtime.RuntimeLevel;
import de.waterdu.atlantis.level.runtime.RuntimeLevelException;
import de.waterdu.atlantis.level.runtime.RuntimeLevelSpec;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.level.runtime.StorageMode;
import de.waterdu.atlantis.level.schematic.SchematicHistory;
import de.waterdu.atlantis.level.schematic.Schematics;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.level.LevelPosition;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundInitializeBorderPacket;
import net.minecraft.network.protocol.game.ClientboundSetBorderSizePacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tests that {@link RuntimeLevels} keeps the files of other levels, moves every player out before a level closes, sends
 * the border of a level, and completes its futures as it promises.
 */
public final class RuntimeLevelSafetyGameTest {

    private static final String BATCH = "atlantis_runtime_level_safety";
    /**
     * The files are made on another thread, and a GameTest server ticks as fast as it can, so a few hundred ticks can be
     * over before a slow disk answers.
     */
    private static final int TIMEOUT = 100000;
    private static final int DEATH_TICKS = 25;

    /**
     * Prevents instantiation.
     */
    private RuntimeLevelSafetyGameTest() {}

    /**
     * Creates a unique short name.
     *
     * @param name the start of the name
     * @return the name with a random part
     */
    private static String unique(String name) {
        return "rt_" + name + "_" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * Creates a spec builder for a persistent superflat level.
     *
     * @param path the path of the level key
     * @return the builder
     */
    private static RuntimeLevelSpec.Builder persistent(String path) {
        return RuntimeLevelSpec.builder(AtlantisGameTests.NAMESPACE, path)
                .generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:stone")
                .storage(StorageMode.PERSISTENT);
    }

    /**
     * Gets the folder of a level in the world.
     *
     * @param server the server
     * @param key the key of the level
     * @return the folder
     */
    private static Path folder(MinecraftServer server, ResourceKey<Level> key) {
        return server.storageSource.getDimensionPath(key);
    }

    /**
     * Finds the folders in the trash whose name starts with the path of a level.
     *
     * @param server the server
     * @param path the path of the level key, without a {@code /}
     * @return the folders
     */
    private static List<Path> trashed(MinecraftServer server, String path) {
        var trash = server.getWorldPath(LevelResource.ROOT).resolve(RuntimeLevels.WORLD_FOLDER).resolve("trash").resolve(AtlantisGameTests.NAMESPACE);
        if (!Files.isDirectory(trash)) {
            return List.of();
        }

        try (var folders = Files.list(trash)) {
            return folders.filter(folder -> folder.getFileName().toString().startsWith(path + "-")).toList();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Writes a file, with its folders.
     *
     * @param file the file
     */
    private static void write(Path file) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, "test");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Stores a definition that has expired and whose files go to the trash, as a server that was stopped finds it.
     *
     * @param key the key of the level
     */
    private static void storeExpired(ResourceKey<Level> key) {
        StoredLevels.put(key, AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR.toString(), 1L, false);
    }

    /**
     * Keeps the file thread of the runtime levels busy until the latch opens, for a minute at most.
     *
     * @param latch the latch
     */
    private static void blockFileThread(CountDownLatch latch) {
        try {
            var field = RuntimeLevels.class.getDeclaredField("IO");
            field.setAccessible(true);
            ((ExecutorService) field.get(null)).execute(() -> {
                try {
                    if (!latch.await(60, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("The latch of the test did not open");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot block the file thread: " + e);
        }
    }

    /**
     * Waits until a future that a step sets is done, and checks its result.
     *
     * @param helper the helper of the running test
     * @param future the holder of the future
     * @param name the name of the operation, for messages
     */
    private static void awaitDone(GameTestHelper helper, AtomicReference<? extends CompletableFuture<?>> future, String name) {
        helper.assertTrue(future.get() != null && future.get().isDone(), name + " not done");
    }

    /**
     * Checks that the deletion of a parent level, made before its child, keeps the live child and its files.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void deletingAParentKeepsItsChild(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var name = unique("parent");
        var parent = persistent(name).build();
        var child = persistent(name + "/child").build();
        var created = RuntimeLevels.create(parent);
        var createdChild = new AtomicReference<CompletableFuture<RuntimeLevel>>();
        var removed = new AtomicReference<CompletableFuture<Void>>();
        var removedChild = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "parent not created"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, created).level().setBlockAndUpdate(new BlockPos(1, -59, 1), Blocks.GOLD_BLOCK.defaultBlockState());
                    createdChild.set(RuntimeLevels.create(child));
                })
                .thenWaitUntil(() -> awaitDone(helper, createdChild, "creation of the child"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, createdChild.get());
                    removed.set(RuntimeLevels.remove(parent.key(), RemoveOptions.deletingFiles()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal of the parent"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, removed.get());
                    var trash = trashed(server, name);
                    helper.assertValueEqual(trash.size(), 1, "folders in the trash");
                    helper.assertTrue(Files.isDirectory(trash.getFirst().resolve("region")), "the files of the parent are not in the trash");
                    helper.assertFalse(Files.exists(trash.getFirst().resolve("child")), "the live child is in the trash");
                    helper.assertTrue(Files.isDirectory(folder(server, child.key())), "the folder of the live child is gone");
                    helper.assertFalse(Files.exists(folder(server, parent.key()).resolve("region")), "the parent kept its chunks");
                    server.getLevel(child.key()).setBlockAndUpdate(new BlockPos(1, -59, 1), Blocks.GOLD_BLOCK.defaultBlockState());
                    removedChild.set(RuntimeLevels.remove(child.key()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removedChild, "removal of the child"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, removedChild.get());
                    helper.assertTrue(Files.isDirectory(folder(server, child.key()).resolve("region")), "the child did not save its chunks");
                    RuntimeLevelGameTest.delete(folder(server, parent.key()));
                    trashed(server, name).forEach(RuntimeLevelGameTest::delete);
                })
                .thenSucceed();
    }

    /**
     * Checks that a parent level can be created after its child, and that the deletion of the child keeps the files of
     * the parent.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void deletingAChildKeepsItsParent(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var name = unique("child_first");
        var parent = persistent(name).build();
        var child = persistent(name + "/child").build();
        var createdChild = RuntimeLevels.create(child);
        var created = new AtomicReference<CompletableFuture<RuntimeLevel>>();
        var removedChild = new AtomicReference<CompletableFuture<Void>>();
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(createdChild.isDone(), "child not created"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, createdChild);
                    created.set(RuntimeLevels.create(parent));
                })
                .thenWaitUntil(() -> awaitDone(helper, created, "creation of the parent"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, created.get()).level().setBlockAndUpdate(new BlockPos(1, -59, 1), Blocks.GOLD_BLOCK.defaultBlockState());
                    removedChild.set(RuntimeLevels.remove(child.key(), RemoveOptions.deletingFiles()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removedChild, "removal of the child"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, removedChild.get());
                    helper.assertFalse(Files.exists(folder(server, child.key())), "the child was not deleted");
                    removed.set(RuntimeLevels.remove(parent.key()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal of the parent"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, removed.get());
                    helper.assertTrue(Files.isDirectory(folder(server, parent.key()).resolve("region")), "the parent lost its chunks");
                    RuntimeLevelGameTest.delete(folder(server, parent.key()));
                    RuntimeLevelGameTest.delete(server.getWorldPath(LevelResource.ROOT).resolve(RuntimeLevels.WORLD_FOLDER).resolve("trash").resolve(AtlantisGameTests.NAMESPACE).resolve(name));
                })
                .thenSucceed();
    }

    /**
     * Checks that a parent level that expired while the server was stopped goes to the trash without its child, which
     * is not loaded.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void anExpiredParentKeepsItsChild(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var name = unique("expired_parent");
        var key = persistent(name).build().key();
        write(folder(server, key).resolve("region/r.0.0.mca"));
        write(folder(server, key).resolve("child/region/r.0.0.mca"));
        storeExpired(key);

        RuntimeLevels.recreatePersistent(server);

        helper.assertFalse(Files.exists(folder(server, key).resolve("region")), "the expired level kept its files");
        helper.assertTrue(Files.exists(folder(server, key).resolve("child/region/r.0.0.mca")), "the child lost its files");
        helper.assertFalse(RuntimeLevelGameTest.definitions(helper).has(key.location().toString()), "the definition stayed");
        RuntimeLevelGameTest.delete(folder(server, key));
        trashed(server, name).forEach(RuntimeLevelGameTest::delete);
        helper.succeed();
    }

    /**
     * Checks what a server start does with each kind of stored level: it creates an untied level again, also one that
     * expires later, whose files stay; it leaves a tied level to its owner; it moves the files of an expired level to the
     * trash; and it keeps the definition and the files of a level whose generator is missing. The check runs between two
     * ticks, as the start does.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void storedLevelsExistAgainAfterAStart(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var generator = AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR.toString();
        var later = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1);
        var untied = persistent(unique("stored_untied")).build().key();
        var expiring = persistent(unique("stored_expiring")).build().key();
        var tied = persistent(unique("stored_tied")).build().key();
        var expired = persistent(unique("stored_expired")).build().key();
        var unknown = persistent(unique("stored_unknown")).build().key();
        var all = List.of(untied, expiring, tied, expired, unknown);
        var file = "data/atlantis_test.dat";
        all.forEach(key -> write(folder(server, key).resolve(file)));
        StoredLevels.put(untied, generator, null, false);
        StoredLevels.put(expiring, generator, later, false);
        StoredLevels.put(tied, generator, null, true);
        StoredLevels.put(expired, generator, 1L, false);
        StoredLevels.put(unknown, "atlantis_test:does_not_exist", null, false);
        var done = new AtomicReference<Boolean>();
        var removed = new AtomicReference<CompletableFuture<Void>>();
        server.tell(new TickTask(server.getTickCount(), () -> {
            RuntimeLevels.recreatePersistent(server);
            done.set(true);
        }));

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(done.get() != null, "the stored levels were not read"))
                .thenExecute(() -> {
                    var definitions = RuntimeLevelGameTest.definitions(helper);
                    for (var key : all) {
                        var live = key == untied || key == expiring;
                        helper.assertTrue((server.getLevel(key) != null) == live, key.location() + " is loaded: " + !live);
                        helper.assertTrue(definitions.has(key.location().toString()) == (key != expired), key.location() + " has a definition: " + (key == expired));
                        helper.assertTrue(Files.exists(folder(server, key).resolve(file)) == (key != expired), key.location() + " has its file: " + (key == expired));
                    }

                    helper.assertValueEqual(RuntimeLevels.get(expiring).expiresAt().toEpochMilli(), later, "time of expiry");
                    helper.assertTrue(StoredLevels.removedKeys().contains(expired.location().toString()), "the expired level is not marked as removed");
                    var trashed = trashed(server, expired.location().getPath());
                    helper.assertTrue(trashed.size() == 1 && Files.exists(trashed.getFirst().resolve(file)), "the files of the expired level are not in the trash: " + trashed);
                    trashed.forEach(RuntimeLevelGameTest::delete);
                    removed.set(CompletableFuture.allOf(RuntimeLevels.remove(untied), RuntimeLevels.remove(expiring)));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, removed.get());
                    StoredLevels.remove(tied);
                    StoredLevels.remove(unknown);
                    all.forEach(key -> RuntimeLevelGameTest.delete(folder(server, key)));
                })
                .thenSucceed();
    }

    /**
     * Checks that an expired definition is dropped when a loaded level uses its key, and that the folder of the key
     * stays. A transient level stands for the startup level, because the GameTest server has only the vanilla levels.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anExpiredDefinitionKeepsALoadedLevel(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = RuntimeLevelGameTest.spec("expired_loaded").build();
        var created = RuntimeLevels.create(spec);
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, created);
                    var file = folder(server, spec.key()).resolve("region/r.0.0.mca");
                    write(file);
                    storeExpired(spec.key());

                    RuntimeLevels.recreatePersistent(server);

                    helper.assertTrue(Files.exists(file), "the files of the loaded level were moved");
                    helper.assertFalse(RuntimeLevelGameTest.definitions(helper).has(spec.key().location().toString()), "the definition stayed");
                    helper.assertFalse(StoredLevels.removedKeys().contains(spec.key().location().toString()), "the loaded level is marked as removed");
                    RuntimeLevelGameTest.delete(folder(server, spec.key()));
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal"))
                .thenSucceed();
    }

    /**
     * Kills a player and ticks its connection until the game takes the player out of its level, as on the death screen.
     *
     * @param helper the helper of the running test
     * @param player the player
     */
    private static void killAndWait(GameTestHelper helper, ServerPlayer player) {
        player.setHealth(0.0F);
        player.die(player.damageSources().genericKill());

        for (var i = 0; i < DEATH_TICKS; i++) {
            player.connection.tick();
        }

        helper.assertTrue(player.isRemoved(), "the dead player is still in its level");
        helper.assertFalse(player.serverLevel().players().contains(player), "the level still lists the dead player");
    }

    /**
     * Checks that a player is alive in the overworld, and that no online player belongs to a level that closed.
     *
     * @param helper the helper of the running test
     * @param uuid the UUID of the player
     * @param closed the key of the closed level
     * @return the player
     */
    private static ServerPlayer assertRespawned(GameTestHelper helper, UUID uuid, ResourceKey<Level> closed) {
        var players = helper.getLevel().getServer().getPlayerList();
        helper.assertTrue(players.getPlayers().stream().noneMatch(online -> online.serverLevel().dimension().equals(closed)), "an online player is still in the closed level");
        var player = players.getPlayer(uuid);
        helper.assertTrue(player != null, "the player is not online");
        helper.assertTrue(player.isAlive() && !player.isRemoved(), "the player is not alive");
        helper.assertTrue(player.serverLevel() == helper.getLevel().getServer().overworld(), "the player is in " + player.serverLevel().dimension().location());
        helper.assertTrue(player.serverLevel().players().contains(player), "the overworld does not list the player");
        helper.assertTrue(player.connection.player == player, "the connection has another player");
        return player;
    }

    /**
     * Checks that a player on the death screen respawns outside a level that is removed with its addon, and that the
     * server goes on when it ticks the connection of the player.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aDeadPlayerLeavesALevelBeforeTheTeardown(GameTestHelper helper) {
        var addonId = unique("addon");
        var spec = RuntimeLevelGameTest.spec("dead_teardown").build();
        var created = RuntimeLevelGameTest.createAs(addonId, spec);
        var player = GameTestPlayers.mock(helper);
        var gone = new AtomicReference<Boolean>();
        var respawned = new AtomicReference<ServerPlayer>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    player.teleportTo(RuntimeLevelGameTest.result(helper, created).level(), 0.5, -59, 0.5, 0, 0);
                    player.setRespawnPosition(spec.key(), new BlockPos(0, -59, 0), 0, true, false);
                    killAndWait(helper, player);
                    RuntimeLevelGameTest.teardownBetweenTicks(helper, addonId, spec.key(), gone);
                })
                .thenWaitUntil(() -> helper.assertTrue(gone.get() != null, "teardown did not run"))
                .thenExecute(() -> {
                    helper.assertTrue(gone.get(), "level was still there when the teardown returned");
                    respawned.set(assertRespawned(helper, player.getUUID(), spec.key()));
                })
                .thenExecuteFor(20, () -> {
                    if (respawned.get() != null) {
                        respawned.get().connection.tick();
                    }
                })
                .thenExecute(() -> {
                    helper.assertTrue(respawned.get().isAlive(), "the player is not alive after the teardown");
                    GameTestPlayers.logOut(respawned.get());
                })
                .thenSucceed();
    }

    /**
     * Checks that a removal by request also respawns a player on the death screen, at the exit of the level, and does
     * not wait for the timeout of the drain.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aDeadPlayerLeavesARemovedLevel(GameTestHelper helper) {
        var spec = RuntimeLevelGameTest.spec("dead_request").exit(leaving -> LevelPosition.of("minecraft:overworld", 40.5, 100, 40.5)).build();
        var created = RuntimeLevels.create(spec);
        var player = GameTestPlayers.mock(helper);
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    player.teleportTo(RuntimeLevelGameTest.result(helper, created).level(), 0.5, -59, 0.5, 0, 0);
                    killAndWait(helper, player);
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, removed.get());
                    var respawned = assertRespawned(helper, player.getUUID(), spec.key());
                    helper.assertTrue(respawned.blockPosition().closerThan(new BlockPos(40, 100, 40), 40), "the player is not at the exit: " + respawned.blockPosition());
                    GameTestPlayers.logOut(respawned);
                })
                .thenSucceed();
    }

    /**
     * A player whose change of level always fails, as if a listener of another mod threw an error.
     */
    private static final class StubbornPlayer extends ServerPlayer {

        private final ResourceKey<Level> stuckIn;

        /**
         * Creates the player.
         *
         * @param level the level of the player
         * @param cookie the cookie of the connection
         * @param stuckIn the key of the level that the player cannot leave
         */
        StubbornPlayer(ServerLevel level, CommonListenerCookie cookie, ResourceKey<Level> stuckIn) {
            super(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation());
            this.stuckIn = stuckIn;
        }

        /**
         * Fails in the level that the player cannot leave.
         *
         * @param transition the transition
         * @return the player
         */
        @Override
        public @Nullable Entity changeDimension(DimensionTransition transition) {
            if (this.level().dimension().equals(this.stuckIn)) {
                throw new IllegalStateException("The GameTest refuses the change of level");
            }
            return super.changeDimension(transition);
        }
    }

    /**
     * Checks that an error for one player does not keep the other players in the level or stop the server, and that the
     * player who cannot leave is disconnected and no longer belongs to the closed level.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anErrorForOnePlayerDoesNotStopTheEvacuation(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = RuntimeLevelGameTest.spec("stubborn").build();
        var created = RuntimeLevels.create(spec);
        var stubborn = GameTestPlayers.mock(helper, new GameProfile(UUID.randomUUID(), "test-stubborn"), cookie -> new StubbornPlayer(helper.getLevel(), cookie, spec.key()));
        var other = GameTestPlayers.mock(helper);
        var removed = new AtomicReference<CompletableFuture<Void>>();
        var closed = new AtomicReference<ServerLevel>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    closed.set(RuntimeLevelGameTest.result(helper, created).level());
                    stubborn.teleportTo(closed.get(), 0.5, -59, 0.5, 0, 0);
                    other.teleportTo(closed.get(), 0.5, -59, 0.5, 0, 0);
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> helper.assertTrue(other.level() == server.overworld(), "the other player was not moved out"))
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, removed.get());
                    helper.assertTrue(server.getPlayerList().getPlayer(stubborn.getUUID()) == null, "the player who cannot leave is still online");
                    helper.assertFalse(stubborn.serverLevel() == closed.get(), "the disconnected player still belongs to the closed level");
                    GameTestPlayers.logOut(other);
                })
                .thenSucceed();
    }

    /**
     * Checks that the future of a removal with deleted files completes on the server thread, after the files are in the
     * trash.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aRemovalWithDeletedFilesCompletesOnTheServerThread(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var name = unique("thread");
        var spec = persistent(name).build();
        var created = RuntimeLevels.create(spec);
        var thread = new AtomicReference<Thread>();
        var trash = new AtomicReference<List<Path>>();
        var latch = new CountDownLatch(1);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, created);
                    blockFileThread(latch);
                    RuntimeLevels.remove(spec.key(), RemoveOptions.deletingFiles()).whenComplete((ignored, error) -> {
                        trash.set(trashed(server, name));
                        thread.set(Thread.currentThread());
                    });
                })
                .thenWaitUntil(() -> helper.assertFalse(RuntimeLevels.isRuntime(spec.key()), "not removed"))
                .thenExecute(latch::countDown)
                .thenWaitUntil(() -> helper.assertTrue(thread.get() != null, "removal did not complete"))
                .thenExecute(() -> {
                    helper.assertTrue(thread.get() == server.getRunningThread(), "completed on " + thread.get());
                    helper.assertValueEqual(trash.get().size(), 1, "folders in the trash at the completion");
                    trash.get().forEach(RuntimeLevelGameTest::delete);
                })
                .thenSucceed();
    }

    /**
     * Gets the size of the last border that the client of a player was told, from the packets since the last call.
     *
     * @param player the player
     * @return the size, or {@code null} if no packet with a border size was sent
     */
    private static @Nullable Double sentBorder(ServerPlayer player) {
        ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection().flushChannel();
        Double size = null;
        for (var packet : GameTestConnections.sent(player)) {
            if (packet instanceof ClientboundInitializeBorderPacket border) {
                size = border.getNewSize();
            } else if (packet instanceof ClientboundSetBorderSizePacket border) {
                size = border.getSize();
            }
        }
        return size;
    }

    /**
     * Checks the size of a border that a client was told.
     *
     * @param helper the helper of the running test
     * @param sent the size that was sent, or {@code null} if none was sent
     * @param expected the expected size
     * @param name what is checked, for messages
     */
    private static void assertBorder(GameTestHelper helper, @Nullable Double sent, double expected, String name) {
        helper.assertTrue(sent != null && sent == expected, name + ": expected " + expected + ", but was " + sent);
    }

    /**
     * Checks that a player gets the border of a level with its own border when it enters, its later changes, and the
     * border of the overworld when it returns, and that after a change of the overworld border the last border that the
     * player in the level gets is still the border of the level.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void playersGetTheBorderOfTheirLevel(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = RuntimeLevelGameTest.spec("border").worldBorder(64).build();
        var created = RuntimeLevels.create(spec);
        var player = GameTestPlayers.mock(helper);
        var outside = GameTestPlayers.mock(helper);
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var level = RuntimeLevelGameTest.result(helper, created).level();
                    var overworld = server.overworld().getWorldBorder();
                    var before = overworld.getSize();
                    sentBorder(player);
                    sentBorder(outside);

                    player.teleportTo(level, 0.5, -59, 0.5, 0, 0);
                    assertBorder(helper, sentBorder(player), 64.0, "border after the entry");

                    level.getWorldBorder().setSize(96);
                    assertBorder(helper, sentBorder(player), 96.0, "border after a change in the level");
                    helper.assertTrue(sentBorder(outside) == null, "a player outside got the border of the level");

                    overworld.setSize(5000);
                    var inside = sentBorder(player);
                    var afterChange = sentBorder(outside);
                    overworld.setSize(before);
                    helper.assertTrue(inside == null || inside == 96.0, "the player in the level got the overworld border " + inside);
                    assertBorder(helper, afterChange, 5000.0, "border of a player in the overworld");

                    sentBorder(player);
                    player.teleportTo(server.overworld(), 0.5, 100, 0.5, 0, 0);
                    assertBorder(helper, sentBorder(player), before, "border after the return");
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, removed.get());
                    GameTestPlayers.logOut(player);
                    GameTestPlayers.logOut(outside);
                })
                .thenSucceed();
    }

    /**
     * Checks that a level without a border of its own still sends the border of the overworld.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aLevelWithoutABorderFollowsTheOverworld(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = RuntimeLevelGameTest.spec("no_border").build();
        var created = RuntimeLevels.create(spec);
        var player = GameTestPlayers.mock(helper);
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    sentBorder(player);
                    player.teleportTo(RuntimeLevelGameTest.result(helper, created).level(), 0.5, -59, 0.5, 0, 0);
                    assertBorder(helper, sentBorder(player), server.overworld().getWorldBorder().getSize(), "border after the entry");
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal"))
                .thenExecute(() -> GameTestPlayers.logOut(player))
                .thenSucceed();
    }

    /**
     * Checks that an addon can create a level again at once when its teardown cancelled the first creation, whose file
     * work still runs.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aCreationWaitsForACancelledOne(GameTestHelper helper) {
        var addonId = unique("addon");
        var spec = RuntimeLevelGameTest.spec("cancelled").build();
        var latch = new CountDownLatch(1);
        blockFileThread(latch);
        var first = RuntimeLevelGameTest.createAs(addonId, spec);
        var gone = new AtomicReference<Boolean>();
        var second = new AtomicReference<CompletableFuture<RuntimeLevel>>();
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(RuntimeLevels.isRuntime(spec.key()), "the first creation did not start"))
                .thenExecute(() -> RuntimeLevelGameTest.teardownBetweenTicks(helper, addonId, spec.key(), gone))
                .thenWaitUntil(() -> helper.assertTrue(gone.get() != null, "teardown did not run"))
                .thenExecute(() -> second.set(RuntimeLevelGameTest.createAs(addonId, spec)))
                .thenExecuteAfter(3, latch::countDown)
                .thenWaitUntil(() -> awaitDone(helper, second, "second creation"))
                .thenExecute(() -> {
                    helper.assertTrue(RuntimeLevelGameTest.failure(helper, first) == RuntimeLevelException.Reason.OWNER_TORN_DOWN, "the first creation was not cancelled");
                    RuntimeLevelGameTest.result(helper, second.get());
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal"))
                .thenExecute(() -> AddonContext.detach(addonId))
                .thenSucceed();
    }

    /**
     * Checks that a teardown keeps no action for a level that was removed or whose creation failed.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aRemovedLevelLeavesNoTeardownAction(GameTestHelper helper) {
        var addonId = unique("addon");
        var spec = RuntimeLevelGameTest.spec("actions").build();
        var context = AddonContext.of(addonId);
        var created = RuntimeLevelGameTest.createAs(addonId, spec);
        var refused = RuntimeLevelGameTest.createAs(addonId, RuntimeLevelGameTest.spec("actions_refused").copyOf(ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "does_not_exist"))).build());
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone() && refused.isDone(), "not done"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, created);
                    helper.assertValueEqual(context.size(), 1, "actions while the level is live");
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal"))
                .thenExecute(() -> {
                    helper.assertValueEqual(context.size(), 0, "actions after the removal");
                    AddonContext.detach(addonId);
                })
                .thenSucceed();
    }

    /**
     * Checks that {@link Entity#teleportTo(ServerLevel, double, double, double, Set, float, float)}, which {@code /tp}
     * uses, keeps an entity out of a level that is being removed, and that the entity stays where it is.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void entitiesCannotTeleportIntoARemovedLevel(GameTestHelper helper) {
        var listener = unique("listener");
        var spec = RuntimeLevelGameTest.spec("teleport_guard").build();
        var created = RuntimeLevels.create(spec);
        var pig = helper.spawn(EntityType.PIG, new BlockPos(1, 2, 1));
        var entered = new AtomicReference<Boolean>();
        AddonOwnership.runAs(listener, () -> Mods.modLoader().event(UEvent.RUNTIME_LEVEL_REMOVING).listen(event -> {
            if (event.level().key().equals(spec.key())) {
                entered.set(pig.teleportTo(event.level().level(), 0.5, -59, 0.5, Set.of(), 0, 0));
            }
            return InteractionResult.PASS;
        }));
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, created);
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal"))
                .thenExecute(() -> {
                    var context = AddonContext.detach(listener);
                    if (context != null) {
                        context.teardown();
                    }

                    helper.assertTrue(entered.get() != null, "the listener did not run");
                    helper.assertFalse(entered.get(), "the entity entered a level that is being removed");
                    helper.assertTrue(pig.isAlive() && !pig.isRemoved() && pig.level() == helper.getLevel(), "the entity did not stay in its level");
                })
                .thenSucceed();
    }

    /**
     * Checks that a player who logged out in a persistent level that is stored, but not loaded, logs in at the world
     * spawn with the vehicle it rode, and keeps its respawn point in the level.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void playerFromAStoredLevelLogsInAtTheSpawn(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var addonId = unique("addon");
        var spec = persistent(unique("stored_login")).build();
        var created = RuntimeLevelGameTest.createAs(addonId, spec);
        var player = GameTestPlayers.mock(helper);
        var gone = new AtomicReference<Boolean>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, created);
                    RuntimeLevelGameTest.teardownBetweenTicks(helper, addonId, spec.key(), gone);
                })
                .thenWaitUntil(() -> helper.assertTrue(gone.get() != null, "teardown did not run"))
                .thenExecute(() -> {
                    StoredLevels.call("markCreated", spec.key());
                    helper.assertTrue(RuntimeLevels.isStoredPersistent(spec.key()), "the level is not stored");
                    player.setRespawnPosition(spec.key(), new BlockPos(0, -59, 0), 0, true, false);
                    player.moveTo(1000.5, -59, 1000.5, 0, 0);
                    var pig = EntityType.PIG.create(server.overworld());
                    pig.moveTo(1000.5, -59, 1000.5, 0, 0);
                    var vehicle = new CompoundTag();
                    pig.save(vehicle);
                    var root = new CompoundTag();
                    root.putUUID("Attach", pig.getUUID());
                    root.put("Entity", vehicle);
                    var saved = new CompoundTag();
                    saved.putString("Dimension", spec.key().location().toString());
                    saved.put("RootVehicle", root);

                    var placed = RuntimeLevels.placeLoggingInPlayer(player, saved);

                    helper.assertValueEqual(placed.getString("Dimension"), "minecraft:overworld", "level of the login");
                    var spawn = server.overworld().getSharedSpawnPos();
                    helper.assertTrue(Math.abs(player.getX() - spawn.getX()) < 64 && Math.abs(player.getZ() - spawn.getZ()) < 64, "player is not near the spawn: " + player.blockPosition());
                    var position = placed.getCompound("RootVehicle").getCompound("Entity").getList("Pos", Tag.TAG_DOUBLE);
                    helper.assertTrue(position.size() == 3 && position.getDouble(0) == player.getX() && position.getDouble(1) == player.getY() && position.getDouble(2) == player.getZ(), "the vehicle is not at the player: " + position);
                    helper.assertTrue(player.getRespawnDimension().equals(spec.key()), "the respawn point was cleared");

                    StoredLevels.call("removeDefinition", spec.key());
                    player.setRespawnPosition(Level.OVERWORLD, null, 0, false, false);
                    AddonContext.detach(addonId);
                    GameTestPlayers.logOut(player);
                    RuntimeLevelGameTest.delete(folder(server, spec.key()));
                })
                .thenSucceed();
    }

    /**
     * The history of a schematic placement in a level that a test chooses.
     */
    private static final class TestHistory extends SchematicHistory {

        /**
         * Creates an empty history.
         *
         * @param level the level of the placement
         */
        TestHistory(ServerLevel level) {
            super(level);
        }
    }

    /**
     * Checks that the undo of a schematic skips a placement in a level that is closed, and gives the newest placement
     * in a level of the server.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void theSchematicUndoSkipsClosedLevels(GameTestHelper helper) {
        var spec = RuntimeLevelGameTest.spec("history").build();
        var created = RuntimeLevels.create(spec);
        var closed = new AtomicReference<ServerLevel>();
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    closed.set(RuntimeLevelGameTest.result(helper, created).level());
                    removed.set(RuntimeLevels.remove(spec.key()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal"))
                .thenExecute(() -> {
                    var live = new TestHistory(helper.getLevel());
                    Schematics.offerHistory(live);
                    Schematics.offerHistory(new TestHistory(closed.get()));
                    helper.assertTrue(Schematics.pollHistory() == live, "the undo did not skip the closed level");
                })
                .thenSucceed();
    }

    /**
     * Checks that a player who logged out in a stored level on a passenger of a boat logs in at the world spawn, and
     * that the boat and its other passenger come along.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void theWholeVehicleFromAStoredLevelComesToTheSpawn(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var addonId = unique("addon");
        var spec = persistent(unique("stored_vehicle")).build();
        var created = RuntimeLevelGameTest.createAs(addonId, spec);
        var player = GameTestPlayers.mock(helper);
        var gone = new AtomicReference<Boolean>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    var level = RuntimeLevelGameTest.result(helper, created).level();
                    player.teleportTo(level, 1000.5, -59, 1000.5, 0, 0);
                    var boat = spawn(level, EntityType.BOAT);
                    var ridden = spawn(level, EntityType.PIG);
                    var other = spawn(level, EntityType.PIG);
                    helper.assertTrue(ridden.startRiding(boat, true) && other.startRiding(boat, true) && player.startRiding(ridden, true), "the vehicle was not built");
                    GameTestPlayers.logOut(player);
                    RuntimeLevelGameTest.teardownBetweenTicks(helper, addonId, spec.key(), gone);
                })
                .thenWaitUntil(() -> helper.assertTrue(gone.get() != null, "teardown did not run"))
                .thenExecute(() -> {
                    StoredLevels.call("markCreated", spec.key());

                    var again = GameTestPlayers.mock(helper, player.getGameProfile());

                    var spawn = server.overworld().getSharedSpawnPos();
                    var group = again.getRootVehicle().getSelfAndPassengers().flatMap(Entity::getSelfAndPassengers).distinct().toList();
                    var places = group.stream().map(entity -> entity.getType().toShortString() + " " + entity.blockPosition()).toList();
                    helper.assertTrue(Math.abs(again.getX() - spawn.getX()) < 64 && Math.abs(again.getZ() - spawn.getZ()) < 64, "the player is not near the spawn: " + places);
                    helper.assertValueEqual(group.size(), 4, "boat, pigs and player: " + places);
                    helper.assertTrue(group.stream().allMatch(entity -> entity.distanceTo(again) < 16), "a part of the vehicle is not at the player: " + places);

                    StoredLevels.call("removeDefinition", spec.key());
                    AddonContext.detach(addonId);
                    GameTestPlayers.logOut(again);
                    RuntimeLevelGameTest.delete(folder(server, spec.key()));
                })
                .thenSucceed();
    }

    /**
     * Adds an entity to a level at the place of the vehicle test.
     *
     * @param level the level
     * @param type the type of the entity
     * @return the entity
     */
    private static Entity spawn(ServerLevel level, EntityType<?> type) {
        var entity = type.create(level);
        if (entity == null) {
            throw new GameTestAssertException("Cannot create " + type);
        }

        entity.moveTo(1000.5, -59, 1000.5, 0, 0);
        level.addFreshEntity(entity);
        return entity;
    }

    /**
     * A player whose respawn always fails, as if a listener of another mod threw an error.
     */
    private static final class UnrespawnablePlayer extends ServerPlayer {

        /**
         * Creates the player.
         *
         * @param level the level of the player
         * @param cookie the cookie of the connection
         */
        UnrespawnablePlayer(ServerLevel level, CommonListenerCookie cookie) {
            super(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation());
        }

        /**
         * Always fails.
         *
         * @param keepInventory {@code true} if the player keeps its inventory
         * @param postDimensionTransition the action after the transition
         * @return nothing
         */
        @Override
        public DimensionTransition findRespawnPositionAndUseSpawnBlock(boolean keepInventory, DimensionTransition.PostDimensionTransition postDimensionTransition) {
            throw new IllegalStateException("The GameTest refuses the respawn");
        }
    }

    /**
     * Checks that a dead player whose respawn fails is disconnected before the level closes, so that its connection
     * does not tick a player in the closed level.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aPlayerWhoseRespawnFailsIsDisconnected(GameTestHelper helper) {
        var addonId = unique("addon");
        var spec = RuntimeLevelGameTest.spec("dead_failing").build();
        var created = RuntimeLevelGameTest.createAs(addonId, spec);
        var player = GameTestPlayers.mock(helper, new GameProfile(UUID.randomUUID(), "test-unrespawnable"), cookie -> new UnrespawnablePlayer(helper.getLevel(), cookie));
        var gone = new AtomicReference<Boolean>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    player.teleportTo(RuntimeLevelGameTest.result(helper, created).level(), 0.5, -59, 0.5, 0, 0);
                    killAndWait(helper, player);
                    RuntimeLevelGameTest.teardownBetweenTicks(helper, addonId, spec.key(), gone);
                })
                .thenWaitUntil(() -> helper.assertTrue(gone.get() != null, "teardown did not run"))
                .thenExecute(() -> {
                    helper.assertTrue(gone.get(), "level was still there when the teardown returned");
                    helper.assertFalse(player.connection.player.serverLevel().dimension().equals(spec.key()), "the connection has a player in the closed level");
                    helper.assertFalse(((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection().isConnected(), "the player is still connected");
                    helper.assertTrue(helper.getLevel().getServer().getPlayerList().getPlayer(player.getUUID()) == null, "the player is still online");
                })
                .thenSucceed();
    }

    /**
     * Checks that a level keeps its {@code data} folder, which only the load of the level makes, when the creation of a
     * level with the key of that folder fails, and when such a level is created and deleted.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aLevelBelowTheDataFolderKeepsTheFolder(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var name = unique("data_parent");
        var parent = persistent(name).build();
        var missing = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "does_not_exist"));
        var created = RuntimeLevels.create(parent);
        var failed = new AtomicReference<CompletableFuture<RuntimeLevel>>();
        var child = new AtomicReference<CompletableFuture<RuntimeLevel>>();
        var removedChild = new AtomicReference<CompletableFuture<Void>>();
        var removed = new AtomicReference<CompletableFuture<Void>>();
        var data = folder(server, parent.key()).resolve("data");

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "parent not created"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, created);
                    helper.assertTrue(Files.isDirectory(data), "the parent has no data folder");
                    failed.set(RuntimeLevels.create(persistent(name + "/data").copyOf(missing).build()));
                })
                .thenWaitUntil(() -> awaitDone(helper, failed, "failed creation"))
                .thenExecute(() -> {
                    helper.assertTrue(RuntimeLevelGameTest.failure(helper, failed.get()) == RuntimeLevelException.Reason.SOURCE_INVALID, "the creation did not fail as expected");
                    helper.assertTrue(Files.isDirectory(data), "the failed creation deleted the data folder of the parent");
                    child.set(RuntimeLevels.create(persistent(name + "/data").build()));
                })
                .thenWaitUntil(() -> awaitDone(helper, child, "creation of the child"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, child.get());
                    removedChild.set(RuntimeLevels.remove(child.get().join().key(), RemoveOptions.deletingFiles()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removedChild, "removal of the child"))
                .thenExecute(() -> {
                    helper.assertTrue(Files.isDirectory(data), "the removal of the child deleted the data folder of the parent");
                    helper.assertFalse(Files.exists(data.resolve("data")), "the child kept its files");
                    removed.set(RuntimeLevels.remove(parent.key()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal of the parent"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.delete(folder(server, parent.key()));
                    RuntimeLevelGameTest.delete(server.getWorldPath(LevelResource.ROOT).resolve(RuntimeLevels.WORLD_FOLDER).resolve("trash").resolve(AtlantisGameTests.NAMESPACE).resolve(name));
                })
                .thenSucceed();
    }

    /**
     * Removes a level as the stop of the server does, through the package-private method of {@link RuntimeLevels}.
     *
     * @param key the key of the level
     * @return the future of the removal
     */
    @SuppressWarnings("unchecked")
    private static CompletableFuture<Void> removeAtShutdown(ResourceKey<Level> key) {
        try {
            var method = RuntimeLevels.class.getDeclaredMethod("remove", ResourceKey.class, RemoveReason.class, RemoveOptions.class);
            method.setAccessible(true);
            return (CompletableFuture<Void>) method.invoke(null, key, RemoveReason.SHUTDOWN, RemoveOptions.defaults());
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot remove the level: " + e);
        }
    }

    /**
     * Checks that a dead player does not respawn when its level is removed at the stop of the server, and that it is
     * saved at the world spawn, still dead, so that it logs in there on the death screen.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aDeadPlayerStaysDeadAtTheStop(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var spec = RuntimeLevelGameTest.spec("dead_stop").build();
        var created = RuntimeLevels.create(spec);
        var player = GameTestPlayers.mock(helper);
        var removed = new AtomicReference<CompletableFuture<Void>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "not created"))
                .thenExecute(() -> {
                    player.teleportTo(RuntimeLevelGameTest.result(helper, created).level(), 1000.5, -59, 1000.5, 0, 0);
                    killAndWait(helper, player);
                    removed.set(removeAtShutdown(spec.key()));
                })
                .thenWaitUntil(() -> awaitDone(helper, removed, "removal"))
                .thenExecute(() -> {
                    RuntimeLevelGameTest.result(helper, removed.get());
                    helper.assertTrue(server.getPlayerList().getPlayer(player.getUUID()) == player && player.connection.player == player, "the player respawned or left");
                    helper.assertTrue(player.isDeadOrDying(), "the player is alive");
                    helper.assertTrue(player.serverLevel() == server.overworld(), "the player still belongs to the closed level");
                    GameTestPlayers.logOut(player);

                    var again = GameTestPlayers.mock(helper, player.getGameProfile());

                    var spawn = server.overworld().getSharedSpawnPos();
                    helper.assertTrue(again.isDeadOrDying(), "the player logged in alive");
                    helper.assertTrue(again.serverLevel() == server.overworld() && Math.abs(again.getX() - spawn.getX()) < 64 && Math.abs(again.getZ() - spawn.getZ()) < 64, "the player is not near the spawn: " + again.blockPosition());
                    GameTestPlayers.logOut(again);
                })
                .thenSucceed();
    }
}
