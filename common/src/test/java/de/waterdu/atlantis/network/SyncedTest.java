package de.waterdu.atlantis.network;

import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.client.network.ClientNetwork;
import de.waterdu.atlantis.network.internal.SyncedValues;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameReader;
import de.waterdu.atlantis.network.internal.frame.FrameSlot;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.test.AddonClasses;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import io.netty.buffer.Unpooled;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.PacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.config.Configurator;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests {@link Synced} and {@link SyncedValues}: the server side is flushed with test viewers, and each viewer passes
 * the frames that it gets to a client side of its own, which applies them as a client does.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class SyncedTest {

    private static final String POINTS = "points";
    private static final String OTHER = "other";

    private final List<String> calls = new ArrayList<>();
    private TestViewer viewer;
    private ServerPlayer player;

    /**
     * Loads the addons {@value #POINTS} and {@value #OTHER} with the classes that declare their synced values, and
     * makes a viewer whose client side is the client of this game.
     */
    @BeforeEach
    void load() {
        SyncedTest.load(POINTS, PointsAddon.class, Score.class);
        SyncedTest.load(OTHER, OtherAddon.class);
        this.viewer = new TestViewer();
        this.player = this.viewer.player();
        this.viewer.install();
    }

    /**
     * Removes the addons and the synced values that the test made.
     */
    @AfterEach
    void unload() {
        Trident.resetForTesting();
        Frames.handleOnClient(FrameKind.SYNC, null);
    }

    /**
     * Checks that the full state of a new connection holds the default value, and that two sets of a value in one tick
     * send one frame with the last value.
     */
    @Test
    void setTwiceInOneTickSendsOnce() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        this.listen(points);
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(1);
        assertThat(this.calls).containsExactly("points 0");

        points.set(this.player, 1);
        points.set(this.player, 2);
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(2);
        assertThat(this.calls).containsExactly("points 0", "points 2");
        assertThat(points.local()).isEqualTo(2);
        assertThat(points.get(this.player)).isEqualTo(2);
    }

    /**
     * Checks that a value set to what the client already has sends nothing, also when it changed and changed back in
     * one tick.
     */
    @Test
    void unchangedValueSendsNothing() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        points.set(this.player, 5);
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(1);

        points.set(this.player, 5);
        SyncedValues.flush(List.of(this.viewer));
        points.set(this.player, 6);
        points.set(this.player, 5);
        SyncedValues.flush(List.of(this.viewer));
        points.set(this.player, 0);
        points.set(this.player, 5);
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(1);
    }

    /**
     * Checks that a client gets every value in one frame when its channel becomes usable, and nothing before, and that
     * a client that joins later gets the global values but not the values of another player.
     */
    @Test
    void joinGetsTheFullState() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        var motd = AddonOwnership.runAs(POINTS, PointsAddon::motd);
        var score = AddonOwnership.runAs(POINTS, PointsAddon::score);
        points.set(this.player, 7);
        motd.set("Welcome");
        this.viewer.canSend = false;
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).isEmpty();
        assertThat(points.local()).isZero();

        this.viewer.canSend = true;
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(1);
        assertThat(points.local()).isEqualTo(7);
        assertThat(motd.local()).isEqualTo("Welcome");
        assertThat(score.local()).isEqualTo(new Score("", 0));

        var later = new TestViewer();
        SyncedValues.flush(List.of(this.viewer, later));
        later.install();

        assertThat(later.sent).hasSize(1);
        assertThat(motd.local()).isEqualTo("Welcome");
        assertThat(points.local()).isZero();
    }

    /**
     * Checks that a global value goes to each player whose client has the addon, encoded with the registries of the
     * viewer.
     */
    @Test
    void globalGoesToEveryEnabledPlayer() {
        var motd = AddonOwnership.runAs(POINTS, PointsAddon::motd);
        var second = new TestViewer();
        SyncedValues.flush(List.of(this.viewer, second));

        motd.set("Hello");
        SyncedValues.flush(List.of(this.viewer, second));

        assertThat(this.viewer.sent).hasSize(2);
        assertThat(second.sent).hasSize(2);
        assertThat(motd.local()).isEqualTo("Hello");

        second.install();

        assertThat(motd.local()).isEqualTo("Hello");
    }

    /**
     * Checks that a value goes only to the players whose client has its addon with the same schema.
     */
    @Test
    void onlyEnabledPlayersGetIt() {
        var motd = AddonOwnership.runAs(POINTS, PointsAddon::motd);
        var level = AddonOwnership.runAs(OTHER, OtherAddon::level);
        var other = new TestViewer();
        other.enabled = Set.of(OTHER);
        SyncedValues.flush(List.of(this.viewer, other));

        assertThat(this.viewer.sent).hasSize(1);
        assertThat(other.sent).hasSize(1);

        motd.set("Only points");
        SyncedValues.flush(List.of(this.viewer, other));

        assertThat(this.viewer.sent).hasSize(2);
        assertThat(other.sent).hasSize(1);

        level.set(5);
        SyncedValues.flush(List.of(this.viewer, other));

        assertThat(this.viewer.sent).hasSize(3);
        assertThat(other.sent).hasSize(2);

        other.install();

        assertThat(motd.local()).isEqualTo("hi");
        assertThat(level.local()).isEqualTo(5);
    }

    /**
     * Checks that a logout drops the values of the player and its queued changes, and that the logout of a
     * reconfiguration keeps them.
     */
    @Test
    void logoutDropsQueuedChanges() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        SyncedValues.flush(List.of(this.viewer));
        points.set(this.player, 4);
        SyncedValues.logout(this.player.getUUID(), true);

        assertThat(points.get(this.player)).isEqualTo(4);

        SyncedValues.logout(this.player.getUUID(), false);
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(1);
        assertThat(points.get(this.player)).isZero();
        assertThat(SyncedValues.players()).isZero();
    }

    /**
     * Checks that a player who joins again after the server dropped its values gets the default value, so that the
     * listeners of the client see that the value of the earlier connection is gone.
     */
    @Test
    void aNewConnectionGetsTheDefaultValue() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        this.listen(points);
        points.set(this.player, 42);
        SyncedValues.flush(List.of(this.viewer));
        SyncedValues.logout(this.player.getUUID(), false);

        var again = new TestViewer(this.viewer.uuid());
        again.install();
        SyncedValues.flush(List.of(again));

        assertThat(again.sent).hasSize(1);
        assertThat(this.calls).containsExactly("points 42", "points 0");
        assertThat(points.local()).isZero();
    }

    /**
     * Checks that a reconfiguration, which keeps the connection and the values of the player on the server, clears the
     * values of the client, and that the login after it sends every value again.
     */
    @Test
    void aReconfigurationSendsEveryValueAgain() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        var motd = AddonOwnership.runAs(POINTS, PointsAddon::motd);
        this.listen(points);
        SyncedValues.login(this.viewer.server, this.viewer.uuid());
        points.set(this.player, 4);
        motd.set("Same");
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(1);

        this.viewer.reconfigure();

        assertThat(points.local()).isZero();
        assertThat(motd.local()).isEqualTo("hi");

        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(2);
        assertThat(points.local()).isEqualTo(4);
        assertThat(motd.local()).isEqualTo("Same");
        assertThat(this.calls).containsExactly("points 4", "points 4");

        points.set(this.player, 6);
        this.viewer.reconfigure();
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(3);
        assertThat(points.local()).isEqualTo(6);
        assertThat(motd.local()).isEqualTo("Same");
    }

    /**
     * Checks that a value with an object of a synchronized registry, an enchanted stack, holds the object of the new
     * registries after a reconfiguration gave the client new ones, so that the client can encode the value again.
     */
    @Test
    void aValueHoldsTheRegistriesOfTheNewConfiguration() {
        var prize = AddonOwnership.runAs(POINTS, PointsAddon::prize);
        var server = SyncedTest.enchantments();
        var stack = new ItemStack(Items.DIAMOND_SWORD);
        stack.enchant(server.registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.SHARPNESS), 5);
        this.viewer.serverAccess = server;
        this.viewer.clientAccess = SyncedTest.enchantments();
        prize.set(this.player, stack);
        SyncedValues.flush(List.of(this.viewer));

        assertThat(prize.local().getEnchantments().size()).isEqualTo(1);

        var renewed = SyncedTest.enchantments();
        this.viewer.reconfigure();
        this.viewer.clientAccess = renewed;
        SyncedValues.flush(List.of(this.viewer));
        var sharpness = renewed.registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.SHARPNESS);

        assertThat(prize.local().getEnchantments().getLevel(sharpness)).isEqualTo(5);
        assertThatCode(() -> ItemStack.STREAM_CODEC.encode(new RegistryFriendlyByteBuf(Unpooled.buffer(), renewed), prize.local())).doesNotThrowAnyException();
    }

    /**
     * Checks that a client that a proxy moved to another server on the same connection gives the default value until
     * the first value of that server comes, not the value of the first server, also when both servers have the addon.
     */
    @Test
    void anotherServerBehindAProxyStartsWithTheDefault() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        points.set(this.player, 5);
        SyncedValues.flush(List.of(this.viewer));

        assertThat(points.local()).isEqualTo(5);

        ClientNetwork.onConfigurationStart(TestConnections.of(this.viewer.client));

        assertThat(points.local()).isZero();
    }

    /**
     * Checks that a value that came before its declaration is forgotten too when a configuration starts, because it
     * holds the old registries.
     */
    @Test
    void aReconfigurationForgetsAKeptValue() {
        this.viewer.client(SyncedTest.sync(POINTS + ":points", 11));

        ClientNetwork.onConfigurationStart(TestConnections.of(this.viewer.client));

        assertThat(AddonOwnership.runAs(POINTS, PointsAddon::points).local()).isZero();
    }

    /**
     * Checks that the teardown of an addon removes its values and their listeners, and the listeners that it added to
     * the values of another addon, that a value of the old code then does nothing, that its name can be declared again,
     * and that the client drops a frame for a value that it no longer knows.
     */
    @Test
    void teardownRemovesValues() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        var level = AddonOwnership.runAs(OTHER, OtherAddon::level);
        this.listen(points);
        AddonOwnership.runAs(POINTS, () -> level.onChange(value -> this.calls.add("level " + value)));
        SyncedValues.flush(List.of(this.viewer));
        this.calls.clear();

        assertThat(AddonRegistries.ownedRegistrations(POINTS)).containsEntry(AddonRegistries.SYNCED, 3);

        var removed = AddonRegistries.teardownRegistries(POINTS);

        assertThat(removed).containsEntry(AddonRegistries.SYNCED, 3);
        assertThat(AddonRegistries.ownedRegistrations(POINTS)).containsEntry(AddonRegistries.SYNCED, 0);
        assertThat(AddonRegistries.ownedRegistrations(OTHER)).containsEntry(AddonRegistries.SYNCED, 1);

        try (var log = LogCapture.atlantis()) {
            points.set(this.player, 9);
            points.set(this.player, 10);
            points.onChange(value -> this.calls.add("stale " + value)).remove();

            assertThat(log.events(Level.WARN)).hasSize(1);
            assertThat(log.events(Level.WARN).getFirst().getMessage().getFormattedMessage()).contains("Declare synced values in the setup method");
        }

        level.set(2);
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(2);
        assertThat(this.calls).isEmpty();
        assertThat(level.local()).isEqualTo(2);

        this.viewer.client(SyncedTest.sync(POINTS + ":points", 9));

        assertThat(points.local()).isZero();
        assertThat(AddonOwnership.runAs(POINTS, PointsAddon::points).get(this.player)).isZero();
    }

    /**
     * Checks that a value that an addon declares again after its teardown, and sets to the value that it had before,
     * goes to the client again. On an integrated host the teardown also removes the value that the host client got, so
     * the host client must see the value and its listener must run, not keep the default.
     */
    @Test
    void aValueDeclaredAgainAfterATeardownIsSentAgain() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        points.set(this.player, 10);
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(1);
        assertThat(points.local()).isEqualTo(10);

        AddonRegistries.teardownRegistries(POINTS);

        assertThat(points.local()).isZero();

        var again = AddonOwnership.runAs(POINTS, PointsAddon::points);
        this.listen(again);
        again.set(this.player, 10);
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(2);
        assertThat(again.local()).isEqualTo(10);
        assertThat(this.calls).containsExactly("points 10");
    }

    /**
     * Checks that the client gives the default value while the addon of a value is off for its connection, such as
     * after a proxy moved the player to a server without the addon, and gives the value again after a reconfiguration
     * on the same server, which turns the addon on and sends the value again.
     */
    @Test
    void clientGivesTheDefaultWhileTheAddonIsOff() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        points.set(this.player, 5);
        SyncedValues.flush(List.of(this.viewer));

        assertThat(points.local()).isEqualTo(5);

        this.viewer.enabled = Set.of(OTHER);

        assertThat(points.local()).isZero();

        this.viewer.enabled = Set.of(POINTS, OTHER);
        this.viewer.reconfigure();
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(2);
        assertThat(points.local()).isEqualTo(5);
    }

    /**
     * Checks that a second declaration of a name of an addon is refused, that a class of another addon declares nothing
     * for the addon that runs, and that code of no addon cannot declare a value.
     */
    @Test
    void secondDeclarationOfANameIsRefused() {
        AddonOwnership.runAs(POINTS, PointsAddon::points);

        assertThatThrownBy(() -> AddonOwnership.runAs(POINTS, PointsAddon::points))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Addon points already declared the synced value points.");
        assertThatThrownBy(() -> AddonOwnership.runAs(OTHER, PointsAddon::motd))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("PointsAddon of addon points declares the synced value motd while addon other runs");
        assertThatThrownBy(() -> Synced.global("motd", String.class, "hi"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("The synced value motd is not declared by an addon. Declare it in the setup method of an addon.");
        assertThat(AddonOwnership.runAs(POINTS, PointsAddon::motd).id()).isEqualTo("points:motd");
    }

    /**
     * Checks that a value of a type that the record codec does not support is refused, that an array type is refused
     * with the advice to use a list in a record, and that a value that the scan of the addon did not find, such as one
     * with a name that is not a constant, is refused with the rule.
     */
    @Test
    void unsupportedTypeIsRefused() {
        assertThatThrownBy(() -> AddonOwnership.runAs(POINTS, () -> Synced.perPlayer("thread", Thread.class, Thread.currentThread())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("java.lang.Thread");
        assertThatThrownBy(() -> AddonOwnership.runAs(POINTS, () -> Synced.global("bytes", byte[].class, new byte[0])))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Arrays are not supported. Use a List in a record.");

        var name = String.valueOf("elsewhere");
        assertThatThrownBy(() -> AddonOwnership.runAs(POINTS, () -> Synced.global(name, Integer.class, 0)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not in the schema of addon points")
                .hasMessageContaining("a name that is a string constant");
        assertThatThrownBy(() -> AddonOwnership.runAs(POINTS, () -> Synced.global("points", Integer.class, 0)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not in the schema of addon points");
    }

    /**
     * Checks that the client gets the default value until the first value comes, and that the server gives the values
     * that it set, with the default for a player without a value.
     *
     * @param loader the test loader
     */
    @Test
    void clientSeesDefaultBeforeTheFirstSync(TestModLoader loader) {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        var motd = AddonOwnership.runAs(POINTS, PointsAddon::motd);
        points.set(this.player, 3);
        motd.set("Set");

        assertThat(points.local()).isZero();
        assertThat(motd.local()).isEqualTo("hi");

        loader.server(mock(MinecraftServer.class));
        try {
            assertThat(motd.get()).isEqualTo("Set");
            assertThat(points.get(this.player)).isEqualTo(3);
            assertThat(points.get(new TestViewer().player())).isZero();
        } finally {
            loader.server(null);
        }
    }

    /**
     * Checks that {@code local()} throws on a dedicated server, with the call to use there, and that {@code get()} works
     * there, also before the server runs.
     */
    @Test
    void localThrowsOnADedicatedServer() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        var motd = AddonOwnership.runAs(POINTS, PointsAddon::motd);
        motd.set("Set");
        SyncedValues.installClient(null, addonId -> false);

        assertThat(motd.get()).isEqualTo("Set");
        assertThatThrownBy(motd::local).isInstanceOf(IllegalStateException.class).hasMessageContaining("dedicated server").hasMessageEndingWith("get().");
        assertThatThrownBy(points::local).isInstanceOf(IllegalStateException.class).hasMessageContaining("dedicated server").hasMessageEndingWith("get(player).");
    }

    /**
     * Checks that {@code get()} throws on a client without a server of its own, also while the client holds a value of the
     * server that it is on, and that {@code local()} works there.
     */
    @Test
    void getThrowsOnAClientWithoutAServer() {
        var motd = AddonOwnership.runAs(POINTS, PointsAddon::motd);
        motd.set("remote");
        SyncedValues.flush(List.of(this.viewer));

        assertThat(motd.local()).isEqualTo("remote");
        assertThatThrownBy(motd::get).isInstanceOf(IllegalStateException.class).hasMessageContaining("no server of its own").hasMessageContaining("local()");
    }

    /**
     * Checks that a value that comes before the client declared it, but that the schema of its addon has, is kept with
     * one warning and applied at the declaration.
     */
    @Test
    void aValueBeforeItsDeclarationIsKept() {
        try (var log = LogCapture.atlantis()) {
            this.viewer.client(SyncedTest.sync(POINTS + ":points", 11));
            this.viewer.client(SyncedTest.sync(POINTS + ":points", 12));

            assertThat(log.events(Level.WARN)).hasSize(1);
            assertThat(log.events(Level.WARN).getFirst().getMessage().getFormattedMessage()).contains("before addon points declared it");
        }

        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);

        assertThat(points.local()).isEqualTo(12);
    }

    /**
     * Checks that the warning for a value that the client did not declare yet comes again after a teardown, and not
     * while a change of the addon runs, because the setup method did not run again then.
     *
     * @throws ReflectiveOperationException if the state of the addon cannot be set
     */
    @Test
    @SuppressWarnings("unchecked")
    void aLateDeclarationWarnsOnceForEachGeneration() throws ReflectiveOperationException {
        var field = AddonReloader.class.getDeclaredField("STATES");
        field.setAccessible(true);
        var states = (Map<String, AddonReloader.State>) field.get(null);
        try (var log = LogCapture.atlantis()) {
            states.put(POINTS, AddonReloader.State.TORN_DOWN);
            this.viewer.client(SyncedTest.sync(POINTS + ":points", 1));
            assertThat(log.events(Level.WARN)).isEmpty();

            states.remove(POINTS);
            this.viewer.client(SyncedTest.sync(POINTS + ":points", 2));
            assertThat(log.events(Level.WARN)).hasSize(1);

            SyncedValues.removeAddon(POINTS);
            this.viewer.client(SyncedTest.sync(POINTS + ":points", 3));
            assertThat(log.events(Level.WARN)).hasSize(2);
        } finally {
            states.remove(POINTS);
        }
    }

    /**
     * Checks that a kept value with bytes left after it is dropped at the declaration with a debug line, as a value
     * that comes after the declaration is.
     */
    @Test
    void aKeptValueWithBytesLeftIsDropped() {
        var level = LogManager.getLogger("Atlantis").getLevel();
        Configurator.setLevel("Atlantis", Level.DEBUG);
        try (var log = LogCapture.atlantis()) {
            this.viewer.client(FrameWriter.write(FrameKind.SYNC, buffer -> {
                VarInt.write(buffer, 1);
                buffer.writeUtf(POINTS + ":points");
                VarInt.write(buffer, 2);
                buffer.writeBytes(new byte[] {5, 5});
            }, access(), PacketFlow.CLIENTBOUND));
            var points = AddonOwnership.runAs(POINTS, PointsAddon::points);

            assertThat(points.local()).isZero();
            assertThat(log.events(Level.DEBUG)).anyMatch(event -> event.getMessage().getFormattedMessage().contains("points:points: 1 bytes are left"));
        } finally {
            Configurator.setLevel("Atlantis", level);
        }
    }

    /**
     * Checks that a flush does not ask the loader for the channel of a client without Atlantis, and that the client
     * gets the full state when its hello comes later.
     */
    @Test
    void aClientWithoutAtlantisIsNotAskedForItsChannel() {
        AddonOwnership.runAs(POINTS, PointsAddon::points);
        this.viewer.hasAtlantis = false;

        SyncedValues.flush(List.of(this.viewer));
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.asked).isZero();
        assertThat(this.viewer.sent).isEmpty();

        this.viewer.hasAtlantis = true;
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(1);
    }

    /**
     * Checks that a connection whose send failed gets every value again later, also a value that did not change since.
     */
    @Test
    void aFailedSendGivesTheFullStateLater() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        this.listen(points);
        SyncedValues.flush(List.of(this.viewer));
        points.set(this.player, 4);

        this.viewer.sends = false;
        SyncedValues.flush(List.of(this.viewer));
        assertThat(this.calls).containsExactly("points 0");

        this.viewer.sends = true;
        SyncedValues.flush(List.of(this.viewer));
        assertThat(this.calls).containsExactly("points 0", "points 4");
    }

    /**
     * Checks that values that together are above the clientbound message cap go in more than one message.
     */
    @Test
    void valuesAboveTheCapGoInMoreMessages() {
        var motd = AddonOwnership.runAs(POINTS, PointsAddon::motd);
        var score = AddonOwnership.runAs(POINTS, PointsAddon::score);
        var text = "x".repeat(AtlantisFrame.MAX_CLIENTBOUND_MESSAGE_SIZE * 2 / 3);
        motd.set(text);
        score.set(this.player, new Score(text, 1));

        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.viewer.sent).hasSize(2);
        assertThat(motd.local()).hasSameSizeAs(text);
        assertThat(score.local().name()).hasSameSizeAs(text);
    }

    /**
     * Checks that the close of an old connection keeps the values of a player whose new connection owns them, and that
     * the close of the new one removes them.
     */
    @Test
    void theCloseOfAnOldConnectionKeepsTheValues() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        var first = new FrameSlot();
        var second = new FrameSlot();
        SyncedValues.login(first.get(PacketFlow.SERVERBOUND), this.player.getUUID());
        points.set(this.player, 7);
        SyncedValues.login(second.get(PacketFlow.SERVERBOUND), this.player.getUUID());

        first.drop();
        assertThat(points.get(this.player)).isEqualTo(7);

        second.drop();
        assertThat(points.get(this.player)).isZero();
    }

    /**
     * Checks that a server stop forgets each connection, also one that never handled its disconnection.
     *
     * @throws ReflectiveOperationException if the open connections cannot be read
     */
    @Test
    void aServerStopForgetsTheConnections() throws ReflectiveOperationException {
        AddonOwnership.runAs(POINTS, PointsAddon::points);
        SyncedValues.flush(List.of(this.viewer));
        var field = Class.forName(SyncedValues.class.getName() + "$Session").getDeclaredField("OPEN");
        field.setAccessible(true);
        assertThat((Set<?>) field.get(null)).isNotEmpty();

        SyncedValues.onServerStopped();

        assertThat((Set<?>) field.get(null)).isEmpty();
    }

    /**
     * Checks that in a client with a server of its own, {@code get()} gives the value of the server and {@code local()}
     * the value of the client, on the server thread and on any other thread.
     *
     * @param loader the test loader
     */
    @Test
    void theNameTellsTheSideAndNotTheThread(TestModLoader loader) {
        var motd = AddonOwnership.runAs(POINTS, PointsAddon::motd);
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        points.set(this.player, 3);
        motd.set("server");
        var server = mock(MinecraftServer.class);
        loader.server(server);
        try {
            for (var onServerThread : List.of(false, true)) {
                when(server.isSameThread()).thenReturn(onServerThread);

                assertThat(motd.get()).isEqualTo("server");
                assertThat(motd.local()).isEqualTo("hi");
                assertThat(points.get(this.player)).isEqualTo(3);
                assertThat(points.local()).isZero();
            }
        } finally {
            loader.server(null);
        }
    }

    /**
     * Checks that the handle of a listener removes only that listener.
     */
    @Test
    void aListenerCanBeRemoved() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        var first = AddonOwnership.runAs(POINTS, () -> points.onChange(value -> this.calls.add("first " + value)));
        AddonOwnership.runAs(POINTS, () -> points.onChange(value -> this.calls.add("second " + value)));

        assertThat(AddonRegistries.ownedRegistrations(POINTS)).containsEntry(AddonRegistries.SYNCED, 3);

        first.remove();
        first.remove();
        points.set(this.player, 3);
        SyncedValues.flush(List.of(this.viewer));

        assertThat(this.calls).containsExactly("second 3");
        assertThat(AddonRegistries.ownedRegistrations(POINTS)).containsEntry(AddonRegistries.SYNCED, 2);
    }

    /**
     * Checks that the listeners of a value run on the client main thread, which {@link Frames} runs the handler of the
     * frame on, as the addon that added them.
     */
    @Test
    void onChangeRunsOnTheClientThread() throws Exception {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        AddonOwnership.runAs(POINTS, () -> points.onChange(value -> this.calls.add(Thread.currentThread().getName() + " " + AddonOwnership.callerAddon() + " " + value)));
        Frames.handleOnClient(FrameKind.SYNC, (listener, connection, frame) -> SyncedValues.receiveOnClient(connection, frame, addon -> true));
        var mainThread = new TestMainThread();
        var network = new Thread(() -> {
            for (var data : SyncedTest.sync(POINTS + ":points", 8)) {
                Frames.acceptOnClient(mock(PacketListener.class), this.viewer.client, access(), data, mainThread);
            }
        }, "Network");
        network.start();
        network.join();

        assertThat(this.calls).isEmpty();

        mainThread.runTasks();

        assertThat(this.calls).containsExactly(Thread.currentThread().getName() + " points 8");
        assertThat(points.local()).isEqualTo(8);
    }

    /**
     * Checks that a fault of a listener is caught and logged once, that the other listeners still run, and that it is
     * not a bad frame.
     */
    @Test
    void aFaultOfAListenerIsCaught() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        AddonOwnership.runAs(POINTS, () -> points.onChange(value -> {
            throw new IllegalStateException("listener " + value);
        }));
        this.listen(points);

        try (var log = LogCapture.atlantis()) {
            points.set(this.player, 1);
            SyncedValues.flush(List.of(this.viewer));

            assertThat(log.events(Level.WARN)).hasSize(1);
            assertThat(log.events(Level.WARN).getFirst().getThrown()).hasMessage("listener 1");
        }

        assertThat(this.calls).containsExactly("points 1");
        assertThat(this.viewer.client.badFrames().count()).isZero();
    }

    /**
     * Checks that the client drops a value that it does not know, or whose addon is off for the connection, and still
     * applies the other values of the frame.
     */
    @Test
    void unknownValuesAreDropped() {
        var points = AddonOwnership.runAs(POINTS, PointsAddon::points);
        var level = AddonOwnership.runAs(OTHER, OtherAddon::level);
        this.viewer.enabled = Set.of(POINTS);
        var frames = FrameWriter.write(FrameKind.SYNC, buffer -> {
            VarInt.write(buffer, 3);
            SyncedTest.entry(buffer, POINTS + ":nope", 1);
            SyncedTest.entry(buffer, OTHER + ":level", 6);
            SyncedTest.entry(buffer, POINTS + ":points", 4);
        }, access(), PacketFlow.CLIENTBOUND);

        this.viewer.client(frames);

        assertThat(points.local()).isEqualTo(4);
        assertThat(level.local()).isEqualTo(1);
    }

    /**
     * Adds a client listener that records each value as the addon that added it.
     *
     * @param value the value to listen to
     */
    private void listen(Synced.PerPlayer<Integer> value) {
        AddonOwnership.runAs(POINTS, () -> value.onChange(changed -> this.calls.add(AddonOwnership.callerAddon() + " " + changed)));
    }

    /**
     * Writes a {@code SYNC} frame with one integer value.
     *
     * @param id the ID of the value
     * @param value the value
     * @return the data of the frames
     */
    private static List<byte[]> sync(String id, int value) {
        return FrameWriter.write(FrameKind.SYNC, buffer -> {
            VarInt.write(buffer, 1);
            SyncedTest.entry(buffer, id, value);
        }, access(), PacketFlow.CLIENTBOUND);
    }

    /**
     * Writes one entry of a {@code SYNC} frame with an integer value.
     *
     * @param buffer the body of the frame
     * @param id the ID of the value
     * @param value the value
     */
    private static void entry(FriendlyByteBuf buffer, String id, int value) {
        buffer.writeUtf(id);
        VarInt.write(buffer, VarInt.getByteSize(value));
        VarInt.write(buffer, value);
    }

    /**
     * Loads an addon whose source holds the bytes of its classes, so that the scan of its schema finds the synced
     * values that they declare.
     *
     * @param id the ID of the addon
     * @param classes the classes of the addon
     */
    private static void load(String id, Class<?>... classes) {
        var container = AddonClasses.container(id, Set.of(), classes);
        Trident.add(container);
        AddonOwnership.register(id, container.classNames());
    }

    /**
     * @return the registries of the test connections
     */
    private static RegistryAccess access() {
        return RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    /**
     * Makes registries with the vanilla enchantments, as a configuration gives them to a client: each call makes new
     * holders.
     *
     * @return the registries
     */
    private static RegistryAccess enchantments() {
        var enchantments = new MappedRegistry<>(Registries.ENCHANTMENT, Lifecycle.stable());
        VanillaRegistries.createLookup().lookupOrThrow(Registries.ENCHANTMENT).listElements()
                .forEach(holder -> enchantments.register(holder.key(), holder.value(), RegistrationInfo.BUILT_IN));
        enchantments.freeze();

        var all = new ArrayList<Registry<?>>();
        SyncedTest.access().registries().forEach(entry -> all.add(entry.value()));
        all.add(enchantments);
        return new RegistryAccess.ImmutableRegistryAccess(all).freeze();
    }

    /**
     * The class of the addon {@value #POINTS} that declares its synced values.
     */
    static final class PointsAddon {

        /**
         * Prevents instantiation.
         */
        private PointsAddon() {}

        /**
         * @return a new declaration of the per-player value {@code points}
         */
        static Synced.PerPlayer<Integer> points() {
            return Synced.perPlayer("points", Integer.class, 0);
        }

        /**
         * @return a new declaration of the global value {@code motd}
         */
        static Synced.Global<String> motd() {
            return Synced.global("motd", String.class, "hi");
        }

        /**
         * @return a new declaration of the per-player value {@code score}
         */
        static Synced.PerPlayer<Score> score() {
            return Synced.perPlayer("score", Score.class, new Score("", 0));
        }

        /**
         * @return a new declaration of the per-player value {@code prize}
         */
        static Synced.PerPlayer<ItemStack> prize() {
            return Synced.perPlayer("prize", ItemStack.class, ItemStack.EMPTY);
        }
    }

    /**
     * The class of the addon {@value #OTHER} that declares its synced value.
     */
    static final class OtherAddon {

        /**
         * Prevents instantiation.
         */
        private OtherAddon() {}

        /**
         * @return a new declaration of the global value {@code level}
         */
        static Synced.Global<Integer> level() {
            return Synced.global("level", Integer.class, 1);
        }
    }

    /**
     * A record value of the addon {@value #POINTS}.
     *
     * @param name a name
     * @param value a value
     */
    record Score(String name, int value) {}

    /**
     * A player and its client: the server side flushes to it, and it passes each frame to a client side of its own.
     */
    private static final class TestViewer implements SyncedValues.Viewer {

        private final UUID uuid;
        private final ServerPlayer player = mock(ServerPlayer.class);
        private final ConnectionFrames server = new ConnectionFrames(PacketFlow.SERVERBOUND);
        private final ConnectionFrames client = new ConnectionFrames(PacketFlow.CLIENTBOUND);
        private final List<List<byte[]>> sent = new ArrayList<>();
        private RegistryAccess serverAccess = SyncedTest.access();
        private RegistryAccess clientAccess = SyncedTest.access();
        private boolean hasAtlantis = true;
        private boolean canSend = true;
        private boolean sends = true;
        private int asked;
        private Set<String> enabled = Set.of(POINTS, OTHER);

        /**
         * Creates the viewer and its mock player with a new UUID.
         */
        TestViewer() {
            this(UUID.randomUUID());
        }

        /**
         * Creates the viewer and its mock player, such as a new connection of a player who joins again.
         *
         * @param uuid the UUID of the player
         */
        TestViewer(UUID uuid) {
            this.uuid = uuid;
            when(this.player.getUUID()).thenReturn(uuid);
        }

        /**
         * @return the mock player of the viewer
         */
        ServerPlayer player() {
            return this.player;
        }

        /**
         * @return the UUID of the player
         */
        @Override
        public UUID uuid() {
            return this.uuid;
        }

        /**
         * @return {@code true} if the client has Atlantis
         */
        @Override
        public boolean hasAtlantis() {
            return this.hasAtlantis;
        }

        /**
         * Counts the call.
         *
         * @return {@code true} if the client has the channel
         */
        @Override
        public boolean canSend() {
            this.asked++;
            return this.canSend;
        }

        /**
         * @param addonId the ID of an addon
         * @return {@code true} if the addon is in the enabled set
         */
        @Override
        public boolean isEnabled(String addonId) {
            return this.enabled.contains(addonId);
        }

        /**
         * @return the registries of the server
         */
        @Override
        public RegistryAccess registryAccess() {
            return this.serverAccess;
        }

        /**
         * @return the server frame state of the connection
         */
        @Override
        public @Nullable ConnectionFrames frames() {
            return this.server;
        }

        /**
         * Records the frames and passes them to the client side.
         *
         * @param frames the data of the frames
         * @return {@code true}, or {@code false} without a send if the connection refuses it
         */
        @Override
        public boolean send(List<byte[]> frames) {
            if (!this.sends) {
                return false;
            }

            this.sent.add(frames);
            this.client(frames);
            return true;
        }

        /**
         * Makes the client side of this viewer the client of this game, with the addons that are on for it.
         */
        void install() {
            SyncedValues.installClient(() -> this.client, addonId -> this.enabled.contains(addonId));
        }

        /**
         * Puts the player back into configuration and logs it in again on the same connection, on both sides.
         */
        void reconfigure() {
            SyncedValues.logout(this.uuid, true);
            ClientNetwork.onConfigurationStart(TestConnections.of(this.client));
            SyncedValues.login(this.server, this.uuid);
        }

        /**
         * Reads frames as the client and applies each whole {@code SYNC} frame.
         *
         * @param frames the data of the frames
         */
        void client(List<byte[]> frames) {
            for (var data : frames) {
                var frame = FrameReader.read(data, this.clientAccess, this.client.parts());
                if (frame != null) {
                    SyncedValues.receiveOnClient(this.client, frame, this.enabled::contains);
                }
            }
        }
    }
}
