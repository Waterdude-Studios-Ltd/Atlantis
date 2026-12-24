package de.waterdu.atlantis.gametest.trident;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.reload.AddonLeakDetector;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.trident.reload.TridentInstrumentation;
import de.waterdu.atlantis.util.server.CommandRegistry;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Gives the Trident GameTests the fixture addon and steps that wait for an {@link AddonReloader} change. The build
 * packs the fixture addon {@value #ID} in five variants into the {@value #RESOURCE_DIRECTORY} resource directory:
 * <ul>
 *     <li>{@code v1}: {@link #version()} returns 1, and the text {@value #GREETING} is {@code Hello.}</li>
 *     <li>{@code v2}: {@link #version()} returns 2, and the text {@value #GREETING} is {@code Hello again.} Only a
 *     method body changes.</li>
 *     <li>{@code schema}: {@link #version()} returns 3, and the main class has a new method.</li>
 *     <li>{@code lang}: the code of {@code v1}, and its lang file adds the text {@code farewell}.</li>
 *     <li>{@code clientapi}: the code of {@code v1}, and a shared class that names the client API of Atlantis.</li>
 * </ul>
 * {@link MixinReloadGameTest} uses the same steps with the fixture addons that have mixins. The steps never block the
 * server thread. They queue the change, wait in a sequence step until its future is done, then check the result.
 */
public final class TridentFixture {

    /**
     * The ID of the fixture addon.
     */
    public static final String ID = "trident_fixture";

    /**
     * The name of the command of the fixture addon.
     */
    public static final String COMMAND = "tridentfixture";

    /**
     * The name of the main class of the fixture addon.
     */
    public static final String MAIN_CLASS = "de.waterdu.tridentfixture.TridentFixtureAddon";

    /**
     * The path of a text in the lang file of the fixture addon.
     */
    public static final String GREETING = "greeting";

    /**
     * The number of listeners that the fixture addon registers.
     */
    public static final int LISTENERS = 2;

    /**
     * The number of command registrants that the fixture addon registers.
     */
    public static final int COMMANDS = 1;

    /**
     * The resource directory of the fixture jars. Its name is not a valid package name, so that NeoForge does not
     * encapsulate it in the module of the test mod.
     */
    public static final String RESOURCE_DIRECTORY = "trident-fixtures";

    /**
     * The system property that turns on hotswap, reload, load and unload.
     */
    public static final String HOTSWAP_PROPERTY = "atlantis.trident.hotswap.enabled";

    /**
     * The GameTest timeout of the Trident tests. The GameTest server does not wait between ticks, so this timeout is
     * short in real time. The steps of the tests wait at most {@link #WAIT_LIMIT} instead.
     */
    public static final int TIMEOUT_TICKS = 10_000_000;

    /**
     * The real time that a step waits for a change or a leak check.
     */
    public static final Duration WAIT_LIMIT = Duration.ofSeconds(60);

    /**
     * The system property that tells which agent the GameTest server must have: {@code none}, {@code stock} (an agent
     * that redefines method bodies) or {@code enhanced} (also schema changes). The Gradle tasks set it, from the
     * {@code gameTestAgent} property.
     */
    public static final String AGENT_PROPERTY = "atlantis.test.agent";

    private static final Duration LEAK_CHECK_INTERVAL = Duration.ofMillis(500);

    private final GameTestHelper helper;
    private final String id;
    private final Path jar;

    /**
     * Creates the fixture for a test, with its own jar path in a new temporary directory.
     *
     * @param helper the helper of the running test
     * @param id the ID of the fixture addon
     * @throws UncheckedIOException if the temporary directory cannot be created
     */
    private TridentFixture(GameTestHelper helper, String id) {
        this.helper = helper;
        this.id = id;

        try {
            this.jar = Files.createTempDirectory("atlantis-trident-gametest").resolve(id + ".jar");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Turns hotswap on with {@value #HOTSWAP_PROPERTY} and creates the fixture for a test of the addon {@value #ID}.
     *
     * @param helper the helper of the running test
     * @return the fixture
     */
    public static TridentFixture create(GameTestHelper helper) {
        return TridentFixture.create(helper, ID);
    }

    /**
     * Turns hotswap on with {@value #HOTSWAP_PROPERTY} and creates the fixture for a test. It fails the test if the
     * server does not have the agent of {@value #AGENT_PROPERTY}, so that a lost agent does not turn the tests of code
     * changes into tests of a refusal.
     *
     * @param helper the helper of the running test
     * @param id the ID of the fixture addon
     * @return the fixture
     */
    public static TridentFixture create(GameTestHelper helper, String id) {
        var expected = System.getProperty(AGENT_PROPERTY);
        var capabilities = TridentInstrumentation.capabilities();
        var actual = capabilities.canChangeSchema() ? "enhanced" : capabilities.canRedefine() ? "stock" : "none";
        helper.assertTrue(expected == null || expected.equals(actual), "the build expects the agent '" + expected + "' but the server has '" + actual + "' (" + capabilities + "). An enhanced agent needs a JetBrains Runtime 21");

        System.setProperty(HOTSWAP_PROPERTY, "true");
        return new TridentFixture(helper, id);
    }

    /**
     * @return the jar path of the fixture addon. A reload reads the addon from this path again.
     */
    public Path jar() {
        return this.jar;
    }

    /**
     * Copies a variant of the fixture addon to {@link #jar()}.
     *
     * @param variant the variant, such as {@code v1}
     */
    public void install(String variant) {
        this.install(variant, this.jar);
    }

    /**
     * Copies a variant of a fixture addon to a path.
     *
     * @param variant the variant, such as {@code v1}
     * @param target the path of the jar, which is replaced if it exists
     */
    public void install(String variant, Path target) {
        var name = "/" + RESOURCE_DIRECTORY + "/trident-fixture-" + variant + ".jar";
        try (InputStream in = TridentFixture.class.getResourceAsStream(name)) {
            if (in == null) {
                this.helper.fail("The fixture jar " + name + " is not on the class path");
                return;
            }

            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            this.helper.fail("Failed to copy the fixture jar " + name + ": " + e);
        }
    }

    /**
     * Adds steps that unload the fixture addon if an earlier test left it loaded.
     *
     * @param sequence the sequence of the test
     * @return the sequence
     */
    public GameTestSequence unloadLeftover(GameTestSequence sequence) {
        return this.change(sequence, "unload of a leftover fixture addon", () -> Trident.isLoaded(this.id) ? AddonReloader.unload(this.id) : CompletableFuture.completedFuture(AddonReloader.Result.success("Not loaded")), result -> {
            this.helper.assertTrue(result.success(), "the leftover fixture addon did not unload: " + result.messages());
            this.helper.assertFalse(Trident.isLoaded(this.id), "the leftover fixture addon is still loaded");
        });
    }

    /**
     * Adds steps that copy a variant to {@link #jar()} and load it, and checks that the load succeeds.
     *
     * @param sequence the sequence of the test
     * @param variant the variant to load
     * @return the sequence
     */
    public GameTestSequence load(GameTestSequence sequence, String variant) {
        return this.change(sequence, "load of " + variant, () -> {
            this.install(variant);
            return AddonReloader.load(this.jar);
        }, result -> this.helper.assertTrue(result.success(), "the load of " + variant + " failed: " + result.messages()));
    }

    /**
     * Adds steps that unload the fixture addon, and checks that the unload succeeds.
     *
     * @param sequence the sequence of the test
     * @return the sequence
     */
    public GameTestSequence unload(GameTestSequence sequence) {
        return this.change(sequence, "unload", () -> AddonReloader.unload(this.id), result -> this.helper.assertTrue(result.success(), "the unload failed: " + result.messages()));
    }

    /**
     * Adds steps that start a change, wait until it finishes and check its result. The change starts on the server
     * thread, and the wait does not block it. The test fails if the change does not finish within
     * {@link #WAIT_LIMIT}.
     *
     * @param sequence the sequence of the test
     * @param description the description of the change for failure messages
     * @param change starts the change
     * @param check checks the result
     * @return the sequence
     */
    public GameTestSequence change(GameTestSequence sequence, String description, Supplier<CompletableFuture<AddonReloader.Result>> change, Consumer<AddonReloader.Result> check) {
        var future = new AtomicReference<CompletableFuture<AddonReloader.Result>>();
        var deadline = new AtomicLong();
        return sequence
                .thenExecute(() -> {
                    deadline.set(System.nanoTime() + WAIT_LIMIT.toNanos());
                    future.set(change.get());
                })
                .thenWaitUntil(() -> this.helper.assertTrue(future.get().isDone() || System.nanoTime() > deadline.get(), "waiting for the " + description))
                .thenExecute(() -> {
                    this.helper.assertTrue(future.get().isDone(), "the " + description + " did not finish within " + WAIT_LIMIT.toSeconds() + " seconds");
                    check.accept(future.get().join());
                });
    }

    /**
     * Adds steps that run {@link AddonLeakDetector#check()} about twice a second until no torn down addon is reachable,
     * and fails if one is still reachable after {@link #WAIT_LIMIT}.
     *
     * @param sequence the sequence of the test
     * @return the sequence
     */
    public GameTestSequence awaitNoLeaks(GameTestSequence sequence) {
        var report = new AtomicReference<AddonLeakDetector.Report>();
        var deadline = new AtomicLong();
        var nextCheck = new AtomicLong();
        return sequence
                .thenExecute(() -> deadline.set(System.nanoTime() + WAIT_LIMIT.toNanos()))
                .thenWaitUntil(() -> {
                    var now = System.nanoTime();
                    this.helper.assertTrue(now >= nextCheck.get(), "waiting for the next leak check");
                    nextCheck.set(now + LEAK_CHECK_INTERVAL.toNanos());
                    report.set(AddonLeakDetector.check());
                    this.helper.assertTrue(report.get().clean() || now > deadline.get(), "torn down generations are still reachable: " + report.get().lines());
                })
                .thenExecute(() -> this.helper.assertTrue(report.get().clean(), "torn down generations are still reachable after " + WAIT_LIMIT.toSeconds() + " seconds: " + report.get().lines()));
    }

    /**
     * Checks that the fixture addon is set up with all of its listeners and commands, and that its command and
     * {@link #version()} return the version.
     *
     * @param version the version that the code must have
     */
    public void assertRunning(int version) {
        this.helper.assertTrue(Trident.isLoaded(ID), "the fixture addon is not loaded");
        this.helper.assertTrue(AddonReloader.state(ID) == AddonReloader.State.LOADED, "the fixture addon is " + AddonReloader.state(ID));
        this.helper.assertTrue(ListenerEvent.countAllOwnedBy(ID) == LISTENERS, "the fixture addon has " + ListenerEvent.countAllOwnedBy(ID) + " listener(s), expected " + LISTENERS);
        this.helper.assertTrue(CommandRegistry.countOwnedBy(ID) == COMMANDS, "the fixture addon has " + CommandRegistry.countOwnedBy(ID) + " command registrant(s), expected " + COMMANDS);
        this.helper.assertTrue(this.version() == version, "version() returns " + this.version() + ", expected " + version);
        this.helper.assertTrue(this.runCommand() == version, "/" + COMMAND + " returns " + this.runCommand() + ", expected " + version);
    }

    /**
     * Checks that the fixture addon is gone: Trident and the loader do not report it, and it has no listeners, command
     * registrants or command node.
     */
    public void assertGone() {
        this.helper.assertFalse(Trident.isLoaded(ID), "Trident still reports the fixture addon as loaded");
        this.helper.assertFalse(Mods.modLoader().isModLoaded(ID), "the loader still reports the fixture addon as loaded");
        this.helper.assertTrue(AddonReloader.state(ID) == AddonReloader.State.UNLOADED, "the fixture addon is " + AddonReloader.state(ID));
        this.helper.assertTrue(ListenerEvent.countAllOwnedBy(ID) == 0, "the fixture addon still has " + ListenerEvent.countAllOwnedBy(ID) + " listener(s)");
        this.helper.assertTrue(CommandRegistry.countOwnedBy(ID) == 0, "the fixture addon still has " + CommandRegistry.countOwnedBy(ID) + " command registrant(s)");
        this.helper.assertTrue(this.commandNode().isEmpty(), "/" + COMMAND + " is still registered");
    }

    /**
     * Calls {@code version()} of the loaded main class of the fixture addon.
     *
     * @return the version of the code that runs
     */
    public int version() {
        return this.version(MAIN_CLASS);
    }

    /**
     * Calls {@code version()} of a class of a fixture addon.
     *
     * @param className the binary name of the class
     * @return the version of the code that runs
     */
    public int version(String className) {
        try {
            var main = Class.forName(className, true, Trident.classLoader());
            return (int) main.getMethod("version").invoke(null);
        } catch (InvocationTargetException e) {
            this.helper.fail("version() failed: " + e.getCause());
        } catch (ReflectiveOperationException | LinkageError e) {
            this.helper.fail("Cannot call version() of " + className + ": " + e);
        }
        return -1;
    }

    /**
     * Runs the command of the fixture addon as the server.
     *
     * @return the result of the command
     */
    public int runCommand() {
        var server = this.helper.getLevel().getServer();
        try {
            return server.getCommands().getDispatcher().execute(COMMAND, server.createCommandSourceStack());
        } catch (CommandSyntaxException e) {
            this.helper.fail("/" + COMMAND + " failed: " + e.getMessage());
            return -1;
        }
    }

    /**
     * @return the top-level node of the command of the fixture addon in the live dispatcher, or an empty optional if
     *     it is not registered
     */
    public Optional<?> commandNode() {
        return Optional.ofNullable(this.helper.getLevel().getServer().getCommands().getDispatcher().getRoot().getChild(COMMAND));
    }

    /**
     * Deletes the jar and its temporary directory.
     */
    public void deleteJar() {
        try {
            Files.deleteIfExists(this.jar);
            Files.deleteIfExists(this.jar.getParent());
        } catch (IOException ignored) {
        }
    }
}
