package de.waterdu.atlantis.gametest.neoforge;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.mod.impl.neoforge.modloader.permission.NeoForgePermissions;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.server.permission.handler.DefaultPermissionHandler;
import net.neoforged.neoforge.server.permission.handler.IPermissionHandler;
import net.neoforged.neoforge.server.permission.nodes.PermissionDynamicContext;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Tests how {@link NeoForgePermissions} finds out that Arclight answers the permission checks.
 */
public final class NeoForgePermissionsGameTest {

    /**
     * Prevents instantiation.
     */
    private NeoForgePermissionsGameTest() {}

    /**
     * Checks that Arclight's handler and a handler that cannot be read count as forwarding, and that the default handler
     * of this server does not.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest
    public static void onlyArclightsHandlerForwards(GameTestHelper helper) {
        helper.assertTrue(NeoForgePermissions.forwardsToBukkit(new Handler(ResourceLocation.parse("arclight:permission"))), "the handler of Arclight");
        helper.assertTrue(NeoForgePermissions.forwardsToBukkit(null), "a handler that cannot be read");
        helper.assertFalse(NeoForgePermissions.forwardsToBukkit(new DefaultPermissionHandler(List.of())), "the default handler");
        helper.assertFalse(NeoForgePermissions.forwardsToBukkit(), "the handler of this server");
        helper.succeed();
    }

    /**
     * A handler that only has an ID.
     *
     * @param getIdentifier the ID
     */
    private record Handler(ResourceLocation getIdentifier) implements IPermissionHandler {

        /**
         * @return no nodes
         */
        @Override
        public Set<PermissionNode<?>> getRegisteredNodes() {
            return Set.of();
        }

        /**
         * @throws UnsupportedOperationException always
         */
        @Override
        public <T> T getPermission(ServerPlayer player, PermissionNode<T> node, PermissionDynamicContext<?>... context) {
            throw new UnsupportedOperationException();
        }

        /**
         * @throws UnsupportedOperationException always
         */
        @Override
        public <T> T getOfflinePermission(UUID player, PermissionNode<T> node, PermissionDynamicContext<?>... context) {
            throw new UnsupportedOperationException();
        }
    }
}
