package de.waterdu.atlantis.gametest.trident;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.AddonSource;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import net.minecraft.gametest.framework.GameTestHelper;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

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
     * The message of {@link Mods#client()} when no client delegate is installed.
     */
    private static final String NO_CLIENT = "Mods.client() is only available on a client after Atlantis' client setup.";

    /**
     * Prevents instantiation.
     */
    private ClientPartGameTest() {}

    /**
     * Checks that the fixture addon loads and runs its setup method, and that the dedicated server cannot load its
     * client classes through the class loader of the addons, has no owner for them, has them in no scan and never
     * bootstrapped them, but still knows their names from the list. The {@link Addon.Client} method did not run, the
     * addon has no client entry point and can still change, and {@link Mods#client()} throws.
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
        var error = ClientPartGameTest.clientError();
        helper.assertTrue(NO_CLIENT.equals(error), "Mods.client() did not throw with the expected message, but gave: " + error);
        helper.succeed();
    }

    /**
     * Calls {@link Mods#client()}, which must throw on a dedicated server.
     *
     * @return the message of the {@link IllegalStateException}, or {@code null} if it did not throw
     */
    private static @Nullable String clientError() {
        try {
            Mods.client();
            return null;
        } catch (IllegalStateException e) {
            return e.getMessage();
        }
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
