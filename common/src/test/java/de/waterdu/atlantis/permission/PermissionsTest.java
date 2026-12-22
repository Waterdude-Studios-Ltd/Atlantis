package de.waterdu.atlantis.permission;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.players.ServerOpList;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests {@link Permissions#check(CommandSourceStack, String, PermissionDefault)} for sources that are not players, and
 * the reflective read of the source that the unit tests of an addon use, and {@link Permissions#isOperator}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class PermissionsTest {

    /**
     * Checks that the source of a stack is read by reflection, as in the unit tests of an addon, where the field is not
     * public.
     */
    @Test
    void theSourceIsReadByReflection() {
        var output = PermissionsTest.output();
        var stack = PermissionsTest.stack(output, 2);

        assertThat(Permissions.sourceByReflection(stack)).isSameAs(output);
        assertThat(Permissions.sourceOf(stack)).isSameAs(output);
    }

    /**
     * Checks that the server with level 4 has every node, and that other sources are checked against the default with
     * their level.
     */
    @Test
    void theConsoleHasEveryNodeAndOtherSourcesHaveTheirLevel() {
        var console = PermissionsTest.stack(mock(MinecraftServer.class), 4);
        var rcon = PermissionsTest.stack(PermissionsTest.output(), 4);
        var commandBlock = PermissionsTest.stack(PermissionsTest.output(), 2);
        var player = PermissionsTest.stack(PermissionsTest.output(), 0);

        assertThat(Permissions.check(console, "mod.node", PermissionDefault.NONE)).isTrue();
        assertThat(Permissions.check(rcon, "mod.node", PermissionDefault.NONE)).isFalse();
        assertThat(Permissions.check(commandBlock, "mod.node", PermissionDefault.GAMEMASTER)).isTrue();
        assertThat(Permissions.check(player, "mod.node", PermissionDefault.GAMEMASTER)).isFalse();
        assertThat(Permissions.check(player, "mod.node", PermissionDefault.ALL)).isTrue();
    }

    /**
     * Checks that creative mode makes only the owner of a singleplayer world an operator, not a guest of a world that is
     * open to LAN.
     *
     * @param loader the test loader, which gets the server of the world
     */
    @Test
    void onlyTheOwnerOfASingleplayerWorldIsAnOperatorInCreativeMode(TestModLoader loader) {
        var owner = new GameProfile(new UUID(0, 1), "owner");
        var guest = new GameProfile(new UUID(0, 2), "guest");
        var server = mock(MinecraftServer.class);
        var players = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(players);
        when(players.getOps()).thenReturn(mock(ServerOpList.class));
        when(server.isSingleplayer()).thenReturn(true);
        when(server.isSingleplayerOwner(owner)).thenReturn(true);
        loader.server(server);

        assertThat(Permissions.isOperator(PermissionsTest.player(owner, true), 4)).isTrue();
        assertThat(Permissions.isOperator(PermissionsTest.player(owner, false), 4)).isFalse();
        assertThat(Permissions.isOperator(PermissionsTest.player(guest, true), 4)).isFalse();
    }

    /**
     * @param profile the profile of the player
     * @param creative {@code true} if the player is in creative mode
     * @return a player who is not on the operator list
     */
    private static ServerPlayer player(GameProfile profile, boolean creative) {
        var player = mock(ServerPlayer.class);
        when(player.getGameProfile()).thenReturn(profile);
        when(player.isCreative()).thenReturn(creative);
        return player;
    }

    /**
     * @param source the source of the stack
     * @param level the permission level of the stack
     * @return a stack without an entity
     */
    private static CommandSourceStack stack(CommandSource source, int level) {
        return new CommandSourceStack(source, Vec3.ZERO, Vec2.ZERO, null, level, "test", Component.literal("test"), null, null);
    }

    /**
     * @return a source that ignores messages
     */
    private static CommandSource output() {
        return new CommandSource() {

            @Override
            public void sendSystemMessage(Component component) {
                // noop
            }

            @Override
            public boolean acceptsSuccess() {
                return false;
            }

            @Override
            public boolean acceptsFailure() {
                return false;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };
    }
}
