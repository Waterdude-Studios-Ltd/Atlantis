package de.waterdu.atlantis.gametest.trident;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.addon.AddonSource;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import net.minecraft.gametest.framework.GameTestHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tests that a dedicated server leaves out the client classes of an addon. The GameTest runs of both loaders put the
 * jar of the fixture addon {@value #CLIENT_ID} in {@code config/atlantis/trident}. Its {@code client} is
 * {@code optional}, and its {@value AddonSource#CLIENT_CLASSES} lists {@value #CLIENT_CLASS} and a nested class. The
 * client class is {@link Bootstrapped}, and its entrypoint would set {@value #BOOTSTRAPPED}. It also has an
 * {@link Addon.Client} method, which would set {@value #CLIENT_RAN}.
 */
public final class ClientPartGameTest {

    /**
     * The ID of the client part fixture addon.
     */
    public static final String CLIENT_ID = "trident_client";

    /**
     * The client class of the fixture addon.
     */
    public static final String CLIENT_CLASS = "de.waterdu.tridentclient.client.ClientThing";

    /**
     * The nested client class of the fixture addon.
     */
    public static final String NESTED_CLIENT_CLASS = CLIENT_CLASS + "$Part";

    /**
     * The main class of the fixture addon.
     */
    public static final String MAIN_CLASS = "de.waterdu.tridentclient.ClientAddon";

    /**
     * The system property that the setup method of the fixture addon sets.
     */
    public static final String SETUP = "atlantis.test.client_part_setup";

    /**
     * The system property that the entrypoint of the client class would set.
     */
    public static final String BOOTSTRAPPED = "atlantis.test.client_part_bootstrapped";

    /**
     * The system property that the client entry point of the client class would set.
     */
    public static final String CLIENT_RAN = "atlantis.test.client_part_client";

    /**
     * The system property that names the class load log of the GameTest server, which the GameTest tasks of both
     * loaders write with {@code -Xlog:class+load}.
     */
    public static final String CLASS_LOAD_LOG = "atlantis.test.classLoadLog";

    /**
     * The client class of the early fixture addon, whose class file is in a folder of the dev addon.
     */
    public static final String DEV_CLIENT_CLASS = "de.waterdu.tridentearly.client.EarlyClientThing";

    private static final Pattern CLASS_LOAD = Pattern.compile("\\] (de\\.waterdu\\.atlantis\\.\\S+)");
    private static final String CLIENT_PACKAGE = "de.waterdu.atlantis.client.";

    /**
     * Prevents instantiation.
     */
    private ClientPartGameTest() {}

    /**
     * Checks that the fixture addon loads and runs its setup method, and that the dedicated server cannot load its
     * client classes through the class loader of the addons, has no owner for them, has them in no scan and never
     * bootstrapped them, but still knows their names from the list. The {@link Addon.Client} method did not run, and
     * the addon has no client entry point and can still change.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_client")
    public static void clientClassesAreAbsentOnADedicatedServer(GameTestHelper helper) {
        var container = Trident.container(CLIENT_ID);
        helper.assertTrue(container != null, "the client part fixture addon is not loaded");
        helper.assertTrue(Boolean.getBoolean(SETUP), "the setup method of the client part fixture addon did not run");
        helper.assertValueEqual(container.mainClass(), MAIN_CLASS, "main class");

        for (var name : List.of(CLIENT_CLASS, NESTED_CLIENT_CLASS)) {
            helper.assertFalse(ClientPartGameTest.canLoad(name), "the class loader of the addons loads the client class " + name);
            helper.assertTrue(Trident.classLoader().getResource(AddonSource.entryName(name)) == null, "the class loader of the addons has the class file of " + name);
            helper.assertTrue(AddonOwnership.ownerOf(name) == null, "the client class " + name + " has an owner");
            helper.assertFalse(container.classNames().contains(name), "the scan of the addon has the client class " + name);
            helper.assertFalse(container.source().classNames().contains(name), "the source of the addon has the client class " + name);
            helper.assertTrue(container.classes().values().stream().noneMatch(names -> names.contains(name)), "the annotation scan of the addon has the client class " + name);
            helper.assertTrue(container.clientClassNames().contains(name), "the addon does not record the client class " + name);
        }

        var bootstrapped = new ArrayList<String>();
        Bootstrapper.forEachAnnotatedClass(Bootstrapped.class, annotated -> bootstrapped.add(annotated.clazz().getName()));
        helper.assertFalse(bootstrapped.contains(CLIENT_CLASS), "the bootstrap scan has the client class");
        helper.assertFalse(Boolean.getBoolean(BOOTSTRAPPED), "the entrypoint of the client class ran");
        helper.assertFalse(Boolean.getBoolean(CLIENT_RAN), "the @Addon.Client method of the client class ran");
        helper.assertTrue(container.clientEntryClass() == null, "the dedicated server found a client entry point");
        helper.assertTrue(AddonRegistries.restartRequiredReason(CLIENT_ID) == null, "the fixture addon needs a restart on a dedicated server");
        helper.succeed();
    }

    /**
     * Checks that the dedicated server cannot load a client class of the dev addon through the class loader of the
     * addons, although its class file is in a folder of the dev addon, and that it loads another class of that addon.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_client")
    public static void aClientClassOfADevFolderIsAbsentOnADedicatedServer(GameTestHelper helper) {
        var container = Trident.container(EarlyMixinGameTest.EARLY_ID);
        helper.assertTrue(container != null, "the early fixture addon is not loaded");
        helper.assertTrue(container.source().isLive(), "the early fixture addon does not load from folders");
        var entry = AddonSource.entryName(DEV_CLIENT_CLASS);
        helper.assertTrue(container.paths().stream().anyMatch(path -> Files.isRegularFile(path.resolve(entry))), "no folder of the dev addon has " + entry);

        helper.assertTrue(container.clientClassNames().contains(DEV_CLIENT_CLASS), "the dev addon does not record the client class");
        helper.assertFalse(ClientPartGameTest.canLoad(DEV_CLIENT_CLASS), "the class loader of the addons loads the client class of the dev addon");
        helper.assertTrue(Trident.classLoader().getResource(entry) == null, "the class loader of the addons has the class file of the client class of the dev addon");
        helper.assertTrue(ClientPartGameTest.canLoad("de.waterdu.tridentearly.EarlyAddon"), "the class loader of the addons does not load the main class of the dev addon");
        helper.succeed();
    }

    /**
     * Checks that the dedicated server loaded no class of {@code de.waterdu.atlantis.client}. It reads the class load
     * log that the GameTest tasks of both loaders write, so it fails in a run without that log, such as an IDE run, and with
     * a log in another form, in which it does not find the main class of Atlantis.
     *
     * @param helper the helper of the running test
     * @throws IOException if the log cannot be read
     */
    @AtlantisGameTest(batch = "trident_client")
    public static void noClientClassLoadsOnADedicatedServer(GameTestHelper helper) throws IOException {
        var log = System.getProperty(CLASS_LOAD_LOG);
        helper.assertTrue(log != null, "the system property " + CLASS_LOAD_LOG + " is not set; run the GameTests with the Gradle task of the loader");

        var path = Path.of(Objects.requireNonNull(log));
        helper.assertTrue(Files.isRegularFile(path), "the class load log " + path.toAbsolutePath() + " does not exist");

        var loaded = new ArrayList<String>();
        try (var lines = Files.lines(path, StandardCharsets.UTF_8)) {
            lines.map(CLASS_LOAD::matcher).filter(Matcher::find).forEach(matcher -> loaded.add(matcher.group(1)));
        }

        helper.assertTrue(loaded.contains(Atlantis.class.getName()), "the class load log does not name the main class of Atlantis, so its form changed");
        loaded.removeIf(name -> !name.startsWith(CLIENT_PACKAGE));
        helper.assertTrue(loaded.isEmpty(), "the dedicated server loaded client classes of Atlantis: " + loaded);
        helper.succeed();
    }

    /**
     * Tries to load a class through the class loader of the addons, without initializing it.
     *
     * @param name the binary name of the class
     * @return {@code true} if the class loads
     */
    private static boolean canLoad(String name) {
        try {
            Class.forName(name, false, Trident.classLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
