package de.waterdu.atlantis.permission;

import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.ServerOperator;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.SimplePluginManager;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Tests {@link BukkitPermissions} with the real {@link SimplePluginManager} and {@link PermissibleBase} of the Bukkit
 * API, and a loader that passes the checks to Bukkit as Arclight does.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class BukkitPermissionsTest {

    private static final int MAX_LEVEL = 4;
    private static final String NODE = "bukkit_test.node";

    private final List<Runnable> queued = new ArrayList<>();
    private final MinecraftServer server = mock(MinecraftServer.class);
    private final Server bukkit = mock(Server.class);
    private SimplePluginManager manager;

    /**
     * Installs a Bukkit server with a new plugin manager, and a Minecraft server whose tasks wait in a list.
     *
     * @param loader the test loader, which gets the Minecraft server
     * @throws ReflectiveOperationException if the Bukkit server cannot be set
     */
    @BeforeEach
    void start(TestModLoader loader) throws ReflectiveOperationException {
        PermissionRegistry.clearForTesting();
        BukkitPermissions.resetForTesting();
        when(this.bukkit.getLogger()).thenReturn(Logger.getLogger("BukkitPermissionsTest"));
        this.manager = new SimplePluginManager(this.bukkit, new SimpleCommandMap(this.bukkit));
        when(this.bukkit.getPluginManager()).thenReturn(this.manager);
        BukkitPermissionsTest.setBukkit(this.bukkit);
        when(this.server.isSameThread()).thenReturn(true);
        doAnswer(invocation -> this.queued.add(invocation.getArgument(0))).when(this.server).execute(any());
        loader.server(this.server);
    }

    /**
     * Removes the Bukkit server and the registered nodes.
     *
     * @throws ReflectiveOperationException if the Bukkit server cannot be removed
     */
    @AfterEach
    void stop() throws ReflectiveOperationException {
        BukkitPermissionsTest.setBukkit(null);
        PermissionRegistry.clearForTesting();
        BukkitPermissions.resetForTesting();
    }

    /**
     * Checks every operator level with every default, without a value, with an attachment for another node, with a grant
     * and with a deny. An explicit value decides, otherwise the exact level of the default.
     *
     * @param kind the kind of permissible of the player
     */
    @ParameterizedTest
    @EnumSource(Kind.class)
    void anExplicitValueDecidesAndElseTheExactLevel(Kind kind) {
        this.assertMatrix(kind, State.REGISTERED);
    }

    /**
     * Checks the same matrix for a node whose first check runs on the server thread.
     *
     * @param kind the kind of permissible of the player
     */
    @ParameterizedTest
    @EnumSource(Kind.class)
    void theFirstCheckOfANodeGivesTheSameResult(Kind kind) {
        this.assertMatrix(kind, State.NEW);
    }

    /**
     * Checks the same matrix for a node whose first check runs on another thread, before its Bukkit permission exists.
     *
     * @param kind the kind of permissible of the player
     */
    @ParameterizedTest
    @EnumSource(Kind.class)
    void aCheckBeforeTheRegistrationGivesTheSameResult(Kind kind) {
        this.assertMatrix(kind, State.NEW_OFF_THREAD);
    }

    /**
     * Checks the matrix again after a Bukkit reload removed every permission, for a player who was online and for one
     * who joins after the reload.
     *
     * @param kind the kind of permissible of the player
     */
    @ParameterizedTest
    @EnumSource(Kind.class)
    void aBukkitReloadChangesNoResult(Kind kind) {
        this.assertMatrix(kind, State.RELOADED);
        this.assertMatrix(kind, State.RELOADED_BEFORE_JOIN);
        this.assertMatrix(kind, State.RELOADED_OFF_THREAD);
    }

    /**
     * Checks that the first check after a Bukkit reload registers every known node again, so that plugins can list them.
     */
    @Test
    void aBukkitReloadRegistersTheKnownNodesAgain() {
        PermissionRegistry.declare("bukkit_test", "bukkit_test.first", PermissionDefault.ALL);
        PermissionRegistry.declare("bukkit_test", "bukkit_test.second", PermissionDefault.OWNER);
        var player = this.player(Kind.BUKKIT, 0, Explicit.NONE, NODE);
        this.check(player, "bukkit_test.first", PermissionDefault.ALL);
        assertThat(this.manager.getPermission("bukkit_test.second")).isNotNull();

        this.manager.clearPlugins();
        this.check(player, "bukkit_test.first", PermissionDefault.ALL);

        assertThat(this.manager.getPermission("bukkit_test.first")).isNotNull();
        assertThat(this.manager.getPermission("bukkit_test.second")).isNotNull();
    }

    /**
     * Checks that a permission that a plugin registers after a Bukkit reload, before Atlantis does, keeps its default
     * and decides through it.
     */
    @Test
    void aPermissionOfAPluginKeepsItsDefaultAfterAReload() {
        var operator = this.player(Kind.BUKKIT, MAX_LEVEL, Explicit.NONE, NODE);
        this.check(operator, NODE, PermissionDefault.OWNER);
        this.manager.clearPlugins();
        this.manager.addPermission(new Permission(NODE, org.bukkit.permissions.PermissionDefault.NOT_OP));

        var allowed = this.check(operator, NODE, PermissionDefault.OWNER);

        assertThat(allowed).isFalse();
        assertThat(this.manager.getPermission(NODE).getDefault()).isEqualTo(org.bukkit.permissions.PermissionDefault.NOT_OP);
        assertThat(this.check(this.player(Kind.BUKKIT, 0, Explicit.NONE, NODE), NODE, PermissionDefault.OWNER)).isTrue();
    }

    /**
     * Checks that a node of an operator who is not in the player list yet uses the Bukkit player of the entity. The
     * server sends the commands of a joining player before it adds the player to the list.
     */
    @Test
    void aJoiningPlayerIsCheckedWithTheBukkitPlayerOfTheEntity() {
        for (var level = 0; level <= MAX_LEVEL; level++) {
            for (var explicit : Explicit.values()) {
                var joining = this.joiningPlayer(level, explicit);

                assertThat(this.check(joining, NODE, PermissionDefault.ADMIN)).as("level %s, %s", level, explicit).isEqualTo(explicit.expected(PermissionDefault.ADMIN, level));
            }
        }
    }

    /**
     * Checks that a changed default counts at once for each player who is online or joins, from each default to each other
     * one.
     *
     * @param kind the kind of permissible of the player
     */
    @ParameterizedTest
    @EnumSource(Kind.class)
    void aChangedDefaultReachesThePlayersWhoAreOnline(Kind kind) {
        for (var from : PermissionDefault.values()) {
            for (var to : PermissionDefault.values()) {
                for (var level = 0; level <= MAX_LEVEL; level++) {
                    var node = "bukkit_test.changed." + from.name().toLowerCase() + "." + to.name().toLowerCase() + "." + level;
                    var listed = this.player(kind, level, Explicit.NONE, node);
                    var joining = this.joiningPlayer(level, Explicit.NONE);
                    doReturn(List.of(listed.bukkit())).when(this.bukkit).getOnlinePlayers();
                    PermissionRegistry.declare("bukkit_test", node, from);
                    assertThat(this.check(listed, node, from)).as("%s, level %s", from, level).isEqualTo(from.test(level));
                    assertThat(this.check(joining, node, from)).as("%s, joining, level %s", from, level).isEqualTo(from.test(level));

                    PermissionRegistry.declare("bukkit_test", node, to);

                    assertThat(this.check(listed, node, to)).as("%s, %s to %s, level %s", kind, from, to, level).isEqualTo(to.test(level));
                    assertThat(this.check(joining, node, to)).as("joining, %s to %s, level %s", from, to, level).isEqualTo(to.test(level));
                }
            }
        }
    }

    /**
     * Checks that a default that changes on another thread counts after the server thread ran the registration.
     */
    @Test
    void aDefaultThatChangesOffTheServerThreadCountsAfterTheRegistration() {
        var player = this.player(Kind.BUKKIT, 0, Explicit.NONE, NODE);
        doReturn(List.of(player.bukkit())).when(this.bukkit).getOnlinePlayers();
        PermissionRegistry.declare("bukkit_test", NODE, PermissionDefault.ALL);
        this.check(player, NODE, PermissionDefault.ALL);

        when(this.server.isSameThread()).thenReturn(false);
        PermissionRegistry.declare("bukkit_test", NODE, PermissionDefault.OWNER);
        when(this.server.isSameThread()).thenReturn(true);
        this.runQueued();

        assertThat(player.bukkit().isPermissionSet(NODE)).isFalse();
        assertThat(this.check(player, NODE, PermissionDefault.OWNER)).isFalse();
    }

    /**
     * Checks that operators keep a node that another thread registered first after a Bukkit reload, when the server thread
     * then registers the other nodes again.
     */
    @Test
    void aNodeThatIsRegisteredFirstAfterAReloadStaysANodeOfAtlantis() {
        PermissionRegistry.declare("bukkit_test", "bukkit_test.first", PermissionDefault.OWNER);
        PermissionRegistry.declare("bukkit_test", "bukkit_test.second", PermissionDefault.OWNER);
        var operator = this.player(Kind.BUKKIT, MAX_LEVEL, Explicit.NONE, NODE);
        this.check(operator, "bukkit_test.first", PermissionDefault.OWNER);
        this.manager.clearPlugins();

        when(this.server.isSameThread()).thenReturn(false);
        this.check(operator, "bukkit_test.first", PermissionDefault.OWNER);
        when(this.server.isSameThread()).thenReturn(true);
        this.runQueued();

        assertThat(this.check(operator, "bukkit_test.second", PermissionDefault.OWNER)).isTrue();
        assertThat(this.check(operator, "bukkit_test.first", PermissionDefault.OWNER)).isTrue();
    }

    /**
     * Checks that operators keep every node when a plugin removes the permission of one node, and that the removed node
     * then follows a stricter default.
     */
    @Test
    void aPluginThatRemovesOnePermissionChangesNoOtherNode() {
        PermissionRegistry.declare("bukkit_test", "bukkit_test.removed", PermissionDefault.ALL);
        PermissionRegistry.declare("bukkit_test", "bukkit_test.other", PermissionDefault.OWNER);
        var operator = this.player(Kind.BUKKIT, MAX_LEVEL, Explicit.NONE, NODE);
        var player = this.player(Kind.BUKKIT, 0, Explicit.NONE, NODE);
        doReturn(List.of(operator.bukkit(), player.bukkit())).when(this.bukkit).getOnlinePlayers();
        this.check(operator, "bukkit_test.removed", PermissionDefault.ALL);

        this.manager.removePermission("bukkit_test.removed");

        assertThat(this.check(player, "bukkit_test.removed", PermissionDefault.ALL)).isTrue();
        assertThat(this.check(operator, "bukkit_test.other", PermissionDefault.OWNER)).isTrue();
        this.manager.removePermission("bukkit_test.removed");
        PermissionRegistry.declare("bukkit_test", "bukkit_test.removed", PermissionDefault.OWNER);
        assertThat(this.check(operator, "bukkit_test.removed", PermissionDefault.OWNER)).isTrue();
        assertThat(this.check(player, "bukkit_test.removed", PermissionDefault.OWNER)).isFalse();
    }

    /**
     * Checks that the default decides for a player without a Bukkit player, although Bukkit gives each operator a node
     * that is not registered yet.
     */
    @Test
    void theDefaultDecidesWithoutABukkitPlayer() {
        when(this.server.isSameThread()).thenReturn(false);
        for (var level = 0; level <= MAX_LEVEL; level++) {
            for (var fallback : PermissionDefault.values()) {
                var player = this.player(Kind.BUKKIT, level, Explicit.NONE, NODE);
                when(this.bukkit.getPlayer(any(UUID.class))).thenReturn(null);

                assertThat(this.check(player, NODE, fallback)).as("level %s, %s", level, fallback).isEqualTo(fallback.test(level));
            }
        }
    }

    /**
     * Checks the limit of a deny of a permission mod. It is the same answer as the one of Bukkit for a node that no plugin
     * sets, so the default decides. For a node with the default {@link PermissionDefault#ALL}, Bukkit gives the node, so
     * the deny counts.
     */
    @Test
    void aDenyOfAPermissionModCountsOnlyForANodeThatEveryoneHas() {
        var loader = mock(ModLoaderDelegate.class);
        when(loader.forwardsPermissionsToBukkit()).thenReturn(true);
        when(loader.checkPermission(any(), anyString(), any())).thenReturn(false);
        var operator = this.player(Kind.BUKKIT, MAX_LEVEL, Explicit.NONE, NODE).player();

        assertThat(BukkitPermissions.check(operator, "bukkit_test.denied.owner", PermissionDefault.OWNER, loader)).isTrue();
        assertThat(BukkitPermissions.check(operator, "bukkit_test.denied.all", PermissionDefault.ALL, loader)).isFalse();
    }

    /**
     * Checks that a value from a permission mod decides when the mod answers before the loader asks Bukkit.
     */
    @Test
    void aValueOfAPermissionModDecides() {
        var loader = mock(ModLoaderDelegate.class);
        when(loader.forwardsPermissionsToBukkit()).thenReturn(true);
        when(loader.checkPermission(any(), anyString(), any())).thenReturn(true);

        assertThat(BukkitPermissions.check(this.player(Kind.BUKKIT, 1, Explicit.NONE, NODE).player(), NODE, PermissionDefault.OWNER, loader)).isTrue();
    }

    /**
     * Checks that the loader decides when Arclight does not pass its checks to Bukkit, also for an operator whom a
     * permission mod denies the node.
     */
    @Test
    void theLoaderDecidesWithoutForwarding() {
        for (var value : List.of(true, false)) {
            for (var level : List.of(0, MAX_LEVEL)) {
                var loader = mock(ModLoaderDelegate.class);
                when(loader.checkPermission(any(), anyString(), any())).thenReturn(value);

                assertThat(BukkitPermissions.check(this.player(Kind.BUKKIT, level, Explicit.NONE, NODE).player(), NODE, PermissionDefault.OWNER, loader)).as("level %s", level).isEqualTo(value);
            }
        }
    }

    /**
     * Checks each operator level, default and explicit value with a node of its own.
     *
     * @param kind the kind of permissible of the player
     * @param state the state of the Bukkit permission at the check
     */
    private void assertMatrix(Kind kind, State state) {
        for (var fallback : PermissionDefault.values()) {
            for (var level = 0; level <= MAX_LEVEL; level++) {
                for (var explicit : Explicit.values()) {
                    var node = "bukkit_test." + state.name().toLowerCase() + "." + fallback.name().toLowerCase() + "." + level + "." + explicit.name().toLowerCase();
                    var player = this.player(kind, level, explicit, node);
                    if (state != State.NEW && state != State.NEW_OFF_THREAD) {
                        this.check(player, node, fallback);
                    }

                    if (state.reloaded) {
                        this.manager.clearPlugins();
                        this.recalculate(player);
                    }

                    if (state == State.RELOADED_BEFORE_JOIN) {
                        player = this.player(kind, level, explicit, node);
                    }

                    when(this.server.isSameThread()).thenReturn(!state.offThread);
                    var first = this.check(player, node, fallback);
                    when(this.server.isSameThread()).thenReturn(true);
                    this.runQueued();
                    var second = this.check(player, node, fallback);

                    var expected = explicit.expected(fallback, level);
                    assertThat(first).as("%s, %s, level %s, %s, %s", kind, state, level, fallback, explicit).isEqualTo(expected);
                    assertThat(second).as("%s, after %s, level %s, %s, %s", kind, state, level, fallback, explicit).isEqualTo(expected);
                }
            }
        }
    }

    /**
     * Checks a node as {@link Permissions} does on Arclight, whose loader asks the Bukkit player and ignores the
     * default.
     *
     * @param player the player to check
     * @param node the node
     * @param fallback the default of the check
     * @return the result
     */
    private boolean check(TestPlayer player, String node, PermissionDefault fallback) {
        var loader = mock(ModLoaderDelegate.class);
        when(loader.forwardsPermissionsToBukkit()).thenReturn(true);
        when(loader.checkPermission(any(), anyString(), any())).thenAnswer(invocation -> player.bukkit().hasPermission(invocation.<String>getArgument(1)));
        return BukkitPermissions.check(player.player(), node, fallback, loader);
    }

    /**
     * Runs the tasks that wait for the server thread.
     */
    private void runQueued() {
        List.copyOf(this.queued).forEach(Runnable::run);
        this.queued.clear();
    }

    /**
     * Recalculates the permissions of a player, as Bukkit does when it registers its own permissions after a reload.
     *
     * @param player the player
     */
    private void recalculate(TestPlayer player) {
        player.bukkit().recalculatePermissions();
    }

    /**
     * Makes a player who is in the Bukkit player list.
     *
     * @param kind the kind of permissible
     * @param level the operator level, or 0 for a player who is not an operator
     * @param explicit the value that a plugin sets
     * @param node the node of the value
     * @return the player
     */
    private TestPlayer player(Kind kind, int level, Explicit explicit, String node) {
        var player = mock(ServerPlayer.class);
        var bukkitPlayer = this.bukkitPlayer(kind, level, explicit, node);
        var uuid = UUID.randomUUID();
        when(player.getUUID()).thenReturn(uuid);
        when(player.hasPermissions(anyInt())).thenAnswer(invocation -> level >= invocation.<Integer>getArgument(0));
        when(this.bukkit.getPlayer(uuid)).thenReturn(bukkitPlayer);
        return new TestPlayer(player, bukkitPlayer);
    }

    /**
     * Makes a player who is not in the Bukkit player list yet, and whose entity gives the Bukkit player, as each entity
     * does on Arclight.
     *
     * @param level the operator level, or 0 for a player who is not an operator
     * @param explicit the value that a plugin sets for {@link #NODE}
     * @return the player
     */
    private TestPlayer joiningPlayer(int level, Explicit explicit) {
        var player = mock(ServerPlayer.class, withSettings().extraInterfaces(BukkitHandle.class));
        var bukkitPlayer = this.bukkitPlayer(Kind.BUKKIT, level, explicit, NODE);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.hasPermissions(anyInt())).thenAnswer(invocation -> level >= invocation.<Integer>getArgument(0));
        when(((BukkitHandle) player).getBukkitEntity()).thenReturn(bukkitPlayer);
        return new TestPlayer(player, bukkitPlayer);
    }

    /**
     * Makes a Bukkit player that asks a permissible.
     *
     * @param kind the kind of permissible
     * @param level the operator level
     * @param explicit the value that a plugin sets
     * @param node the node of the value
     * @return the Bukkit player
     */
    private Player bukkitPlayer(Kind kind, int level, Explicit explicit, String node) {
        var player = mock(Player.class);
        when(player.isOp()).thenReturn(level > 0);
        var permissible = kind == Kind.BUKKIT ? new PermissibleBase(player) : new PluginPermissible(this.manager, player, explicit, node);
        if (kind == Kind.BUKKIT && explicit != Explicit.NONE) {
            var plugin = mock(Plugin.class);
            when(plugin.isEnabled()).thenReturn(true);
            permissible.addAttachment(plugin, explicit == Explicit.OTHER_NODE ? node + ".other" : node, explicit != Explicit.DENY);
        }

        when(player.isPermissionSet(anyString())).thenAnswer(invocation -> permissible.isPermissionSet(invocation.<String>getArgument(0)));
        when(player.hasPermission(anyString())).thenAnswer(invocation -> permissible.hasPermission(invocation.<String>getArgument(0)));
        doAnswer(invocation -> {
            permissible.recalculatePermissions();
            return null;
        }).when(player).recalculatePermissions();
        return player;
    }

    /**
     * Sets the server of {@link Bukkit}, which {@link Bukkit#setServer} allows only once.
     *
     * @param server the server, or {@code null} to remove it
     * @throws ReflectiveOperationException if the field cannot be written
     */
    private static void setBukkit(@Nullable Server server) throws ReflectiveOperationException {
        var field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, server);
    }

    /**
     * The permissible of a player.
     */
    private enum Kind {

        BUKKIT,
        PLUGIN,
    }

    /**
     * The value that a plugin sets for the node.
     */
    private enum Explicit {

        NONE,
        OTHER_NODE,
        GRANT,
        DENY;

        /**
         * @param fallback the default of the check
         * @param level the operator level of the player
         * @return the correct result of the check
         */
        boolean expected(PermissionDefault fallback, int level) {
            return this == GRANT || (this != DENY && fallback.test(level));
        }
    }

    /**
     * The state of the Bukkit permission of the node at the check.
     */
    private enum State {

        REGISTERED(false, false),
        NEW(false, false),
        NEW_OFF_THREAD(false, true),
        RELOADED(true, false),
        RELOADED_BEFORE_JOIN(true, false),
        RELOADED_OFF_THREAD(true, true);

        private final boolean reloaded;
        private final boolean offThread;

        /**
         * @param reloaded {@code true} if a Bukkit reload removed the permission
         * @param offThread {@code true} if the check runs on another thread than the server thread
         */
        State(boolean reloaded, boolean offThread) {
            this.reloaded = reloaded;
            this.offThread = offThread;
        }
    }

    /**
     * Has the method that CraftBukkit adds to each entity.
     */
    public interface BukkitHandle {

        /**
         * @return the Bukkit player of the entity
         */
        Player getBukkitEntity();
    }

    /**
     * A player and the Bukkit player of the player.
     *
     * @param player the Minecraft player
     * @param bukkit the Bukkit player
     */
    private record TestPlayer(ServerPlayer player, Player bukkit) {}

    /**
     * Acts as the permissible of LuckPerms: it keeps the values itself and has no attachments. A node with a Bukkit
     * default for the player counts as set, and an operator has each node that is not set.
     */
    private static final class PluginPermissible extends PermissibleBase {

        private final SimplePluginManager manager;
        private final ServerOperator operator;
        private final Explicit explicit;
        private final String node;

        /**
         * @param manager the plugin manager, which holds the Bukkit defaults
         * @param operator tells if the player is an operator
         * @param explicit the value of the node
         * @param node the node with the value
         */
        private PluginPermissible(SimplePluginManager manager, ServerOperator operator, Explicit explicit, String node) {
            super(operator);
            this.manager = manager;
            this.operator = operator;
            this.explicit = explicit;
            this.node = node;
        }

        /**
         * @param name the node
         * @return {@code true} if the plugin or a Bukkit default sets the node
         */
        @Override
        public boolean isPermissionSet(String name) {
            return this.isExplicit(name) || this.isDefault(name);
        }

        /**
         * @param name the node
         * @return the value of the plugin, else {@code true} for a Bukkit default and for each operator
         */
        @Override
        public boolean hasPermission(String name) {
            if (this.isExplicit(name)) {
                return this.explicit == Explicit.GRANT;
            }
            return this.isDefault(name) || this.operator.isOp();
        }

        /**
         * Does nothing, because {@link PermissibleBase} calls this before the fields are set and this permissible keeps
         * no calculated values.
         */
        @Override
        public void recalculatePermissions() {}

        /**
         * @param name the node
         * @return {@code true} if the plugin sets the node
         */
        private boolean isExplicit(String name) {
            return name.equals(this.node) && (this.explicit == Explicit.GRANT || this.explicit == Explicit.DENY);
        }

        /**
         * @param name the node
         * @return {@code true} if a Bukkit default gives the node to the player
         */
        private boolean isDefault(String name) {
            return this.manager.getDefaultPermissions(this.operator.isOp()).stream().anyMatch(permission -> permission.getName().equals(name));
        }
    }
}
