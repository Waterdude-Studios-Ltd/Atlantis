package de.waterdu.atlantis.util.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.server.ServerLifecycleEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import org.apache.logging.log4j.Level;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link CommandRegistry} on a hybrid server, with a {@link HybridCommands} double that acts as Arclight's
 * command map: the live dispatcher is built from the map, and holds the same node objects as the source dispatcher.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class CommandRegistryHybridTest {

    /**
     * Removes the hybrid double and the test gate.
     */
    @AfterEach
    void resetHybrid() {
        CommandRegistry.gateForTesting(null, null);
        CommandRegistry.hybridForTesting(null);
    }

    /**
     * Checks that a refresh on a hybrid server builds the command on the source dispatcher, puts the new node in the
     * command map in place of the old node, and rebuilds the live dispatcher, without a warning.
     *
     * @param loader the test mod loader that gets the mock server
     * @throws CommandSyntaxException if the command cannot run
     */
    @Test
    void aRefreshPublishesTheNewNodeAndRebuildsTheLiveDispatcher(TestModLoader loader) throws CommandSyntaxException {
        var hybrid = new FakeHybrid();
        CommandRegistry.hybridForTesting(hybrid);
        var name = CommandRegistryHybridTest.freshName();
        var generation = new AtomicInteger(1);
        AddonOwnership.runAs("addon_hybrid", () -> CommandRegistration.register(() -> List.of(name), dispatcher -> CommandRegistryHybridTest.build(dispatcher, name, generation.get())));
        var server = hybrid.start(loader);
        var old = hybrid.source.getRoot().getChild(name);

        generation.set(2);
        try (var log = LogCapture.atlantis()) {
            Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));

            assertThat(log.events(Level.WARN)).isEmpty();
        }

        var current = hybrid.source.getRoot().getChild(name);
        assertThat(current).isNotNull().isNotSameAs(old);
        assertThat(hybrid.map.get(name)).isSameAs(current);
        assertThat(hybrid.syncs.get()).isEqualTo(2);
        assertThat(hybrid.live.get().getRoot().getChild(name)).isSameAs(current);
        assertThat(hybrid.live.get().execute(name, null)).isEqualTo(2);
    }

    /**
     * Checks that a teardown on a hybrid server removes the node from the source dispatcher and the command map, and
     * that the rebuilt live dispatcher no longer has the command.
     *
     * @param loader the test mod loader that gets the mock server
     */
    @Test
    void aTeardownRemovesTheCommandFromTheMapAndTheLiveDispatcher(TestModLoader loader) {
        var hybrid = new FakeHybrid();
        CommandRegistry.hybridForTesting(hybrid);
        var name = CommandRegistryHybridTest.freshName();
        AddonOwnership.runAs("addon_hybrid_teardown", () -> CommandRegistration.register(() -> List.of(name), dispatcher -> CommandRegistryHybridTest.build(dispatcher, name, 1)));
        var server = hybrid.start(loader);
        Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));

        AddonContext.of("addon_hybrid_teardown").teardown();

        assertThat(hybrid.source.getRoot().getChild(name)).isNull();
        assertThat(hybrid.map).doesNotContainKey(name);
        assertThat(hybrid.live.get().getRoot().getChild(name)).isNull();
    }

    /**
     * Checks that a command that an addon registers while the server runs goes to the source dispatcher and the
     * command map, so that players get it and a later rebuild of the live dispatcher keeps it.
     *
     * @param loader the test mod loader that gets the mock server
     * @throws CommandSyntaxException if the command cannot run
     */
    @Test
    void aRegistrationWhileTheServerRunsIsPublished(TestModLoader loader) throws CommandSyntaxException {
        var hybrid = new FakeHybrid();
        CommandRegistry.hybridForTesting(hybrid);
        hybrid.start(loader);
        var name = CommandRegistryHybridTest.freshName();

        AddonOwnership.runAs("addon_hybrid_late", () -> CommandRegistry.register(dispatcher -> CommandRegistryHybridTest.build(dispatcher, name, 5)));

        assertThat(hybrid.source.getRoot().getChild(name)).isNotNull();
        assertThat(hybrid.map.get(name)).isSameAs(hybrid.source.getRoot().getChild(name));
        assertThat(hybrid.live.get().execute(name, null)).isEqualTo(5);
    }

    /**
     * Checks that a failed update of the command map logs one warning and falls back: the live dispatcher still gets
     * the new node, and no exception reaches the caller.
     *
     * @param loader the test mod loader that gets the mock server
     * @throws CommandSyntaxException if the command cannot run
     */
    @Test
    void aFailedPublishFallsBackToTheLiveDispatcher(TestModLoader loader) throws CommandSyntaxException {
        var hybrid = new FakeHybrid();
        CommandRegistry.hybridForTesting(hybrid);
        var name = CommandRegistryHybridTest.freshName();
        var generation = new AtomicInteger(1);
        AddonOwnership.runAs("addon_hybrid_broken", () -> CommandRegistration.register(() -> List.of(name), dispatcher -> CommandRegistryHybridTest.build(dispatcher, name, generation.get())));
        var server = hybrid.start(loader);
        hybrid.broken = true;

        generation.set(2);
        try (var log = LogCapture.atlantis()) {
            Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));
            generation.set(3);
            Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));

            assertThat(log.events(Level.WARN)).hasSize(1);
            assertThat(log.events(Level.WARN).getFirst().getMessage().getFormattedMessage()).contains("hybrid");
        }

        assertThat(hybrid.live.get().execute(name, null)).isEqualTo(3);
        assertThat(hybrid.source.execute(name, null)).isEqualTo(3);
    }

    /**
     * Checks that a name that the command map refuses, because a plugin command has it, is logged: players can use
     * the command only through {@code /minecraft:<name>}.
     *
     * @param loader the test mod loader that gets the mock server
     */
    @Test
    void aNameThatAPluginCommandHasIsLogged(TestModLoader loader) {
        var hybrid = new FakeHybrid();
        CommandRegistry.hybridForTesting(hybrid);
        var name = CommandRegistryHybridTest.freshName();
        hybrid.plugins.add(name);
        AddonOwnership.runAs("addon_hybrid_plugin", () -> CommandRegistration.register(() -> List.of(name), dispatcher -> CommandRegistryHybridTest.build(dispatcher, name, 1)));
        var server = hybrid.start(loader);

        try (var log = LogCapture.atlantis()) {
            Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));

            assertThat(log.events(Level.WARN)).anyMatch(event -> {
                var message = event.getMessage().getFormattedMessage();
                return message.contains("addon_hybrid_plugin") && message.contains("plugin command") && message.contains("/minecraft:" + name);
            });
        }
    }

    /**
     * Checks that the changes of several registrants in one batch, as in one apply step of a reinit, update the
     * command map and build the live dispatcher once.
     *
     * @param loader the test mod loader that gets the mock server
     * @throws CommandSyntaxException if a command cannot run
     */
    @Test
    void oneBatchWithSeveralRegistrantsPublishesOnce(TestModLoader loader) throws CommandSyntaxException {
        var hybrid = new FakeHybrid();
        CommandRegistry.hybridForTesting(hybrid);
        var first = CommandRegistryHybridTest.freshName();
        var second = CommandRegistryHybridTest.freshName();
        var generation = new AtomicInteger(1);
        Runnable setup = () -> {
            CommandRegistration.register(() -> List.of(first), dispatcher -> CommandRegistryHybridTest.build(dispatcher, first, generation.get()));
            CommandRegistration.register(() -> List.of(second), dispatcher -> CommandRegistryHybridTest.build(dispatcher, second, generation.get()));
        };
        AddonOwnership.runAs("addon_hybrid_batch", setup);
        var server = hybrid.start(loader);
        var old = hybrid.source.getRoot().getChild(first);
        var before = hybrid.syncs.get();

        generation.set(2);
        CommandRegistry.batch(() -> {
            CommandRegistryHybridTest.teardown("addon_hybrid_batch");
            AddonOwnership.runAs("addon_hybrid_batch", setup);
            return Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));
        });

        assertThat(hybrid.syncs.get() - before).isEqualTo(1);
        assertThat(hybrid.map.get(first)).isNotSameAs(old).isSameAs(hybrid.source.getRoot().getChild(first));
        assertThat(hybrid.map.get(second)).isSameAs(hybrid.source.getRoot().getChild(second));
        assertThat(hybrid.live.get().execute(first, null)).isEqualTo(2);
        assertThat(hybrid.live.get().execute(second, null)).isEqualTo(2);
    }

    /**
     * Checks that the start of the server, whose {@link UEvent#SERVER_STARTED} listeners build several registrations
     * again, updates the command map and builds the live dispatcher once.
     *
     * @param loader the test mod loader that gets the mock server
     * @throws CommandSyntaxException if a command cannot run
     */
    @Test
    void theServerStartedEventPublishesOnce(TestModLoader loader) throws CommandSyntaxException {
        var hybrid = new FakeHybrid();
        CommandRegistry.hybridForTesting(hybrid);
        var first = CommandRegistryHybridTest.freshName();
        var second = CommandRegistryHybridTest.freshName();
        var generation = new AtomicInteger(1);
        AddonOwnership.runAs("addon_hybrid_started", () -> {
            CommandRegistration.register(() -> List.of(first), dispatcher -> CommandRegistryHybridTest.build(dispatcher, first, generation.get()));
            CommandRegistration.register(() -> List.of(second), dispatcher -> CommandRegistryHybridTest.build(dispatcher, second, generation.get()));
        });
        hybrid.start(loader);
        var before = hybrid.syncs.get();

        generation.set(2);
        loader.fireServerStarted();

        assertThat(hybrid.syncs.get() - before).isEqualTo(1);
        assertThat(hybrid.live.get().execute(first, null)).isEqualTo(2);
        assertThat(hybrid.live.get().execute(second, null)).isEqualTo(2);
    }

    /**
     * Checks that a hybrid server that is not Arclight gets only the changes to the live dispatcher: the command map
     * and the source dispatcher keep the node of the first build.
     *
     * @param loader the test mod loader that gets the mock server
     * @throws CommandSyntaxException if the command cannot run
     */
    @Test
    void aHybridThatIsNotArclightChangesOnlyTheLiveDispatcher(TestModLoader loader) throws CommandSyntaxException {
        var hybrid = new FakeHybrid();
        CommandRegistry.gateForTesting(() -> false, () -> hybrid);
        var name = CommandRegistryHybridTest.freshName();
        var generation = new AtomicInteger(1);
        AddonOwnership.runAs("addon_hybrid_other", () -> CommandRegistration.register(() -> List.of(name), dispatcher -> CommandRegistryHybridTest.build(dispatcher, name, generation.get())));
        var server = hybrid.start(loader);
        var old = hybrid.source.getRoot().getChild(name);

        generation.set(2);
        Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));

        assertThat(hybrid.syncs.get()).isEqualTo(1);
        assertThat(hybrid.map.get(name)).isSameAs(old);
        assertThat(hybrid.source.getRoot().getChild(name)).isSameAs(old);
        assertThat(hybrid.live.get().execute(name, null)).isEqualTo(2);
    }

    /**
     * Checks that Arclight gets the changes through the command map: the source dispatcher and the map get the new
     * node, and the live dispatcher is built again.
     *
     * @param loader the test mod loader that gets the mock server
     * @throws CommandSyntaxException if the command cannot run
     */
    @Test
    void arclightChangesTheCommandMap(TestModLoader loader) throws CommandSyntaxException {
        var hybrid = new FakeHybrid();
        CommandRegistry.gateForTesting(() -> true, () -> hybrid);
        var name = CommandRegistryHybridTest.freshName();
        var generation = new AtomicInteger(1);
        AddonOwnership.runAs("addon_hybrid_arclight", () -> CommandRegistration.register(() -> List.of(name), dispatcher -> CommandRegistryHybridTest.build(dispatcher, name, generation.get())));
        var server = hybrid.start(loader);
        var old = hybrid.source.getRoot().getChild(name);

        generation.set(2);
        Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));

        assertThat(hybrid.syncs.get()).isEqualTo(2);
        assertThat(hybrid.map.get(name)).isNotSameAs(old).isSameAs(hybrid.source.getRoot().getChild(name));
        assertThat(hybrid.live.get().execute(name, null)).isEqualTo(2);
    }

    /**
     * Checks that a name that a plugin command has is logged once for its owner: not again at later publishes, also
     * not in a batch that tears the owner down and sets it up again, as a reload does. After a teardown that leaves
     * the owner without commands, the next refusal is logged again.
     *
     * @param loader the test mod loader that gets the mock server
     */
    @Test
    void aRefusedNameIsLoggedOnceForItsOwner(TestModLoader loader) {
        var hybrid = new FakeHybrid();
        CommandRegistry.hybridForTesting(hybrid);
        var name = CommandRegistryHybridTest.freshName();
        hybrid.plugins.add(name);
        Runnable setup = () -> CommandRegistration.register(() -> List.of(name), dispatcher -> CommandRegistryHybridTest.build(dispatcher, name, 1));
        AddonOwnership.runAs("addon_hybrid_refused", setup);
        var server = hybrid.start(loader);

        try (var log = LogCapture.atlantis()) {
            Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));
            Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));
            for (var reload = 0; reload < 2; reload++) {
                CommandRegistry.batch(() -> {
                    CommandRegistryHybridTest.teardown("addon_hybrid_refused");
                    AddonOwnership.runAs("addon_hybrid_refused", setup);
                    return Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));
                });
            }

            assertThat(CommandRegistryHybridTest.refusals(log, name)).isEqualTo(1);
        }

        CommandRegistryHybridTest.teardown("addon_hybrid_refused");
        try (var log = LogCapture.atlantis()) {
            AddonOwnership.runAs("addon_hybrid_refused", setup);

            assertThat(CommandRegistryHybridTest.refusals(log, name)).isEqualTo(1);
        }
    }

    /**
     * Counts the warnings that a plugin command has the name.
     *
     * @param log the captured log
     * @param name the name of the command
     * @return the number of warnings
     */
    private static long refusals(LogCapture log, String name) {
        return log.events(Level.WARN).stream()
                .map(event -> event.getMessage().getFormattedMessage())
                .filter(message -> message.contains("plugin command") && message.contains("/minecraft:" + name))
                .count();
    }

    /**
     * Adds a command that returns the generation.
     *
     * @param dispatcher the dispatcher
     * @param name the name of the command
     * @param generation the value that the command returns
     */
    private static void build(CommandDispatcher<CommandSourceStack> dispatcher, String name, int generation) {
        for (var free : CommandRegistration.free(dispatcher, List.of(name), "addon")) {
            dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal(free).executes(context -> generation));
        }
    }

    /**
     * Tears the addon down as a runtime change does: its live context is detached first, so that its next setup
     * records into a new context.
     *
     * @param addon the ID of the addon
     */
    private static void teardown(String addon) {
        var context = AddonContext.detach(addon);
        if (context != null) {
            context.teardown();
        }
    }

    /**
     * Creates a random command name, so that each test gets its own commands.
     *
     * @return a new command name
     */
    private static String freshName() {
        return "atlantis_test_" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * Acts as Arclight: the source dispatcher is the one that the loader event filled, the map holds a node for each
     * name, and each sync builds a new live dispatcher from the map with the same node objects.
     */
    private static final class FakeHybrid implements HybridCommands {

        private final CommandDispatcher<CommandSourceStack> source = new CommandDispatcher<>();
        private final Map<String, CommandNode<CommandSourceStack>> map = new LinkedHashMap<>();
        private final AtomicReference<CommandDispatcher<CommandSourceStack>> live = new AtomicReference<>(this.source);
        private final AtomicInteger syncs = new AtomicInteger();
        private final Set<String> plugins = new HashSet<>();
        private volatile boolean broken;

        /**
         * Builds the source dispatcher, fills the map from it and syncs, as Arclight does before the server has
         * started.
         *
         * @param loader the test mod loader that gets the mock server
         * @return the mock server
         */
        private MinecraftServer start(TestModLoader loader) {
            CommandRegistry.registerAll(this.source);
            for (var child : this.source.getRoot().getChildren()) {
                this.map.put(child.getName(), child);
            }

            this.sync();
            var server = CommandRegistrationTest.server(this.live::get);
            loader.server(server);
            return server;
        }

        /**
         * Gives the source dispatcher.
         *
         * @param server the server
         * @return the source dispatcher
         */
        @Override
        public @Nullable CommandDispatcher<CommandSourceStack> source(MinecraftServer server) {
            return this.source;
        }

        /**
         * Removes the stale nodes from the map, adds the new nodes under the names that no plugin command has, and
         * syncs. It throws if the double is broken.
         *
         * @param server the server
         * @param stale finds the nodes to remove from the map
         * @param added the nodes to add to the map
         * @return the names that a plugin command has
         */
        @Override
        public List<String> publish(MinecraftServer server, Predicate<CommandNode<CommandSourceStack>> stale, Collection<CommandNode<CommandSourceStack>> added) {
            if (this.broken) {
                throw new IllegalStateException("The command map cannot be read.");
            }

            var refused = new ArrayList<String>();
            this.map.values().removeIf(stale);
            for (var node : added) {
                if (this.plugins.contains(node.getName())) {
                    refused.add(node.getName());
                } else {
                    this.map.putIfAbsent(node.getName(), node);
                }
            }

            this.sync();
            return refused;
        }

        /**
         * Builds a new live dispatcher from the map.
         */
        private void sync() {
            var dispatcher = new CommandDispatcher<CommandSourceStack>();
            for (var node : this.map.values()) {
                dispatcher.getRoot().addChild(node);
            }

            this.live.set(dispatcher);
            this.syncs.incrementAndGet();
        }
    }
}
