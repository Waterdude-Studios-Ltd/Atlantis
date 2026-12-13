package de.waterdu.atlantis.gametest.network;

import com.mojang.brigadier.CommandDispatcher;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.trident.TineContainer;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.util.server.CommandRegistry;
import de.waterdu.atlantis.util.server.command.VanillaArguments;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tests that Atlantis and its Tines never stop a client from joining: a vanilla client, or a client of the other
 * loader, with or without Atlantis. The loaders check three things at a join, and each test covers one:
 * <ul>
 *     <li>the argument types in the command tree, which every client must read;</li>
 *     <li>the entries of the built-in registries, which a client without the mod does not have;</li>
 *     <li>the network channels: NeoForge refuses a client that lacks a channel that is not optional, and Fabric
 *     sends only on channels that the client has.</li>
 * </ul>
 * Data-driven registries, such as dimension types, are safe: the server sends their entries in full, as for a data
 * pack.
 */
public final class ClientCompatibilityGameTest {

    private static final String NEOFORGE_NETWORK = "net.neoforged.neoforge.network.registration.NetworkRegistry";
    private static final String FABRIC_NETWORK = "net.fabricmc.fabric.impl.networking.PayloadTypeRegistryImpl";
    private static final List<String> FABRIC_REGISTRIES = List.of("CONFIGURATION_C2S", "CONFIGURATION_S2C", "PLAY_C2S", "PLAY_S2C");

    /**
     * Prevents instantiation.
     */
    private ClientCompatibilityGameTest() {}

    /**
     * Checks that every command of Atlantis and of the loaded Tines has only argument types that every client can
     * read, in the tree that the registrants build and in the live tree of {@code /atlantis}.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void commandsSendOnlyVanillaArgumentTypes(GameTestHelper helper) {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        CommandRegistry.registerAll(dispatcher);
        var registered = VanillaArguments.nonVanilla(dispatcher.getRoot());
        var atlantis = helper.getLevel().getServer().getCommands().getDispatcher().getRoot().getChild(Atlantis.ID);

        helper.assertTrue(registered.isEmpty(), "commands have argument types that only some clients can read: " + registered);
        helper.assertTrue(atlantis != null, "/atlantis is not registered");
        helper.assertTrue(VanillaArguments.nonVanilla(atlantis).isEmpty(), "/atlantis has argument types that only some clients can read: " + VanillaArguments.nonVanilla(atlantis));
        helper.succeed();
    }

    /**
     * Checks that no built-in registry has an entry of Atlantis or of a loaded Tine. A client of another loader, or a
     * vanilla client, does not have such an entry.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void noBuiltInRegistryHasAnEntryOfAtlantis(GameTestHelper helper) {
        var namespaces = ClientCompatibilityGameTest.namespaces();
        var entries = new ArrayList<String>();
        for (var registry : BuiltInRegistries.REGISTRY) {
            for (var key : registry.keySet()) {
                if (namespaces.contains(key.getNamespace())) {
                    entries.add(registry.key().location() + " " + key);
                }
            }
        }

        helper.assertTrue(entries.isEmpty(), "built-in registries have entries that only clients with Atlantis have: " + entries);
        helper.succeed();
    }

    /**
     * Checks the network channels of Atlantis and of the loaded Tines. On NeoForge each channel must be optional. On
     * Fabric there must be none: a channel needs a sender that checks {@code canSend} first, and this test must then
     * list it.
     *
     * @param helper the helper of the running test
     * @throws ReflectiveOperationException if the channels of the loader cannot be read
     */
    @AtlantisGameTest
    public static void noChannelIsRequiredOnTheClient(GameTestHelper helper) throws ReflectiveOperationException {
        var namespaces = ClientCompatibilityGameTest.namespaces();
        var loader = ClientCompatibilityGameTest.class.getClassLoader();
        List<String> required;
        if (ClientCompatibilityGameTest.exists(NEOFORGE_NETWORK, loader)) {
            required = ClientCompatibilityGameTest.requiredNeoForgeChannels(Class.forName(NEOFORGE_NETWORK, true, loader), namespaces);
        } else if (ClientCompatibilityGameTest.exists(FABRIC_NETWORK, loader)) {
            required = ClientCompatibilityGameTest.fabricChannels(Class.forName(FABRIC_NETWORK, true, loader), namespaces);
        } else {
            helper.fail("cannot find the network registry of NeoForge or Fabric");
            return;
        }

        helper.assertTrue(required.isEmpty(), "channels that a client must have: " + required);
        helper.succeed();
    }

    /**
     * Gives the namespaces of Atlantis and of the loaded Tines.
     *
     * @return the namespaces
     */
    private static Set<String> namespaces() {
        var namespaces = new HashSet<String>();
        namespaces.add(Atlantis.ID);
        for (TineContainer tine : Trident.tines()) {
            namespaces.add(tine.id());
        }
        return namespaces;
    }

    /**
     * Checks if a class exists.
     *
     * @param name the name of the class
     * @param loader the class loader to ask
     * @return {@code true} if the class exists
     */
    private static boolean exists(String name, ClassLoader loader) {
        try {
            Class.forName(name, false, loader);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * Finds the NeoForge payload registrations in the namespaces that are not optional. NeoForge refuses a client
     * without such a channel ({@code NetworkRegistry.initializeOtherConnection}).
     *
     * @param registry the class {@code NetworkRegistry}
     * @param namespaces the namespaces to check
     * @return the IDs of the registrations that are not optional
     * @throws ReflectiveOperationException if the registrations cannot be read
     */
    private static List<String> requiredNeoForgeChannels(Class<?> registry, Set<String> namespaces) throws ReflectiveOperationException {
        var field = registry.getDeclaredField("PAYLOAD_REGISTRATIONS");
        field.setAccessible(true);
        var required = new ArrayList<String>();
        for (var registrations : ((Map<?, ?>) field.get(null)).values()) {
            for (var entry : ((Map<?, ?>) registrations).entrySet()) {
                var id = (ResourceLocation) entry.getKey();
                var registration = entry.getValue();
                if (namespaces.contains(id.getNamespace()) && !(boolean) registration.getClass().getMethod("optional").invoke(registration)) {
                    required.add(id.toString());
                }
            }
        }
        return required;
    }

    /**
     * Finds the Fabric payload types in the namespaces.
     *
     * @param registry the class {@code PayloadTypeRegistryImpl}
     * @param namespaces the namespaces to check
     * @return the IDs of the payload types, with the registry that has each
     * @throws ReflectiveOperationException if the payload types cannot be read
     */
    private static List<String> fabricChannels(Class<?> registry, Set<String> namespaces) throws ReflectiveOperationException {
        var types = registry.getDeclaredField("packetTypes");
        types.setAccessible(true);
        var channels = new ArrayList<String>();
        for (var name : FABRIC_REGISTRIES) {
            for (var id : ((Map<?, ?>) types.get(registry.getField(name).get(null))).keySet()) {
                if (namespaces.contains(((ResourceLocation) id).getNamespace())) {
                    channels.add(name + " " + id);
                }
            }
        }
        return channels;
    }
}
