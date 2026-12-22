package de.waterdu.atlantis.gametest.loader;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.VersionStatus;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.PermissionRegistry;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;

import java.nio.file.Files;
import java.util.List;

/**
 * Tests the {@code ModLoaderDelegate} of the running loader.
 */
public final class ModLoaderDelegateGameTest {

    /**
     * Prevents instantiation.
     */
    private ModLoaderDelegateGameTest() {}

    /**
     * Checks the server, the dedicated server flag, the config directory and {@code isModLoaded} of the delegate.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void environment(GameTestHelper helper) {
        var loader = Mods.modLoader();

        helper.assertTrue(loader.server() == helper.getLevel().getServer(), "server()");
        helper.assertTrue(loader.isDedicatedServer(), "isDedicatedServer()");
        helper.assertTrue(Files.isDirectory(loader.configDir()), "configDir() is not a directory");
        helper.assertTrue(loader.isModLoaded("atlantis"), "isModLoaded(atlantis)");
        helper.assertFalse(loader.isModLoaded("atlantis_does_not_exist"), "isModLoaded(unknown)");
        helper.succeed();
    }

    /**
     * Checks that {@code SERVER_STARTING} fired once for the running server, with that server in its payload.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void serverStartingHasTheServer(GameTestHelper helper) {
        helper.assertValueEqual(ServerStartingRecorder.starts(), 1, "SERVER_STARTING count");
        helper.assertTrue(ServerStartingRecorder.server() == helper.getLevel().getServer(), "SERVER_STARTING server");
        helper.succeed();
    }

    /**
     * Checks that a persistent runtime level that is stored exists again before the first tick, so that players who logged
     * out in it find it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aStoredLevelExistsBeforeTheFirstTick(GameTestHelper helper) {
        helper.assertTrue(ServerStartingRecorder.hadTheStoredLevel(), "the stored level did not exist before the first tick");
        helper.assertTrue(RuntimeLevels.isRuntime(ServerStartingRecorder.STORED_LEVEL), "the stored level is no runtime level");
        helper.succeed();
    }

    /**
     * Checks that {@code mods()} lists Atlantis with its display name and a version check that uses its update URL.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void modsListsAtlantis(GameTestHelper helper) {
        var atlantis = Mods.modLoader().mods().stream().filter(mod -> mod.id().equals("atlantis")).findFirst().orElse(null);

        helper.assertTrue(atlantis != null, "mods() does not list atlantis");
        helper.assertValueEqual(atlantis.displayName(), "Atlantis", "display name");
        helper.assertTrue(atlantis.versionCheck() != null, "version check");
        helper.assertTrue(atlantis.versionCheck().get().status() != VersionStatus.NO_URL, "atlantis has no update URL");
        helper.succeed();
    }

    /**
     * Checks that the annotation scan finds {@link Mods} and {@code AtlantisLevelRegistry} as {@link Bootstrapped}
     * classes.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void scanFindsBootstrappedClasses(GameTestHelper helper) {
        var scan = Mods.modLoader().scanAnnotatedClasses(List.of(Bootstrapped.class));

        var names = scan.get(Bootstrapped.class);
        helper.assertTrue(names != null && names.contains(Mods.class.getName()), "Mods is not found");
        helper.assertTrue(names.contains("de.waterdu.atlantis.level.level.AtlantisLevelRegistry"), "AtlantisLevelRegistry is not found");
        helper.succeed();
    }

    /**
     * Checks that the delegate does not report a mock player as a fake player.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void mockPlayersAreNotFakePlayers(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);

        helper.assertFalse(Mods.modLoader().isFakePlayer(player), "isFakePlayer");
        helper.succeed();
    }

    /**
     * Checks that the block hooks allow a survival player to place and break dirt, and that the player cannot harvest
     * stone by hand.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void blockHooksAllowASurvivalPlayer(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        player.setGameMode(GameType.SURVIVAL);
        var dirt = helper.absolutePos(new BlockPos(1, 2, 1));
        var stone = helper.absolutePos(new BlockPos(2, 2, 1));
        helper.setBlock(new BlockPos(1, 2, 1), Blocks.DIRT);
        helper.setBlock(new BlockPos(2, 2, 1), Blocks.STONE);
        var loader = Mods.modLoader();

        helper.assertTrue(loader.canPlaceBlock(player, dirt.above()), "canPlaceBlock");
        helper.assertTrue(loader.onBlockBreak(player, dirt, Blocks.DIRT.defaultBlockState()), "onBlockBreak");
        helper.assertTrue(loader.onEntityDestroyBlock(player, dirt, Blocks.DIRT.defaultBlockState()), "onEntityDestroyBlock");
        helper.assertTrue(loader.canHarvest(player, dirt, Blocks.DIRT.defaultBlockState()), "canHarvest(dirt)");
        helper.assertFalse(loader.canHarvest(player, stone, Blocks.STONE.defaultBlockState()), "canHarvest(stone) by hand");
        helper.succeed();
    }

    /**
     * Checks that the loader gives the default of a node that no permission mod sets.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void checkPermissionUsesTheDefault(GameTestHelper helper) {
        var loader = Mods.modLoader();
        var player = GameTestPlayers.mock(helper);

        helper.assertTrue(loader.checkPermission(player, "atlantis_test.loader", PermissionDefault.ALL), "ALL");
        helper.assertFalse(loader.checkPermission(player, "atlantis_test.loader", PermissionDefault.NONE), "NONE");
        helper.succeed();
    }

    /**
     * Checks that the loader finds the permission manifest of Atlantis among the resources of the mods.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void readModResourcesFindsTheAtlantisManifest(GameTestHelper helper) {
        var manifests = Mods.modLoader().readModResources(PermissionRegistry.MANIFEST);

        helper.assertTrue(manifests.containsKey(Atlantis.ID), "no manifest for atlantis in " + manifests.keySet());
        helper.succeed();
    }
}
