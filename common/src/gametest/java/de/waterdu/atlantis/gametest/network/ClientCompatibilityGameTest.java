package de.waterdu.atlantis.gametest.network;

import com.mojang.brigadier.CommandDispatcher;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.util.server.CommandRegistry;
import de.waterdu.atlantis.util.server.command.VanillaArguments;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Tests that Atlantis and its addons never stop a client from joining: a vanilla client, or a client of the other
 * loader, with or without Atlantis. The loaders check three things at a join, and each test covers one:
 * <ul>
 *     <li>the argument types in the command tree, which every client must read;</li>
 *     <li>the entries of the built-in registries, which a client without the mod does not have;</li>
 *     <li>the network channels: NeoForge refuses a client that lacks a channel that is not optional, and Fabric
 *     sends only on channels that the client has. The only channel is the optional {@code atlantis:main}, and every
 *     send on it checks first with the loader that the peer has it.</li>
 * </ul>
 * Data-driven registries, such as dimension types, are safe: the server sends their entries in full, as for a data
 * pack.
 */
public final class ClientCompatibilityGameTest {

    private static final String NEOFORGE_NETWORK = "net.neoforged.neoforge.network.registration.NetworkRegistry";
    private static final String FABRIC_NETWORK = "net.fabricmc.fabric.impl.networking.PayloadTypeRegistryImpl";
    private static final List<String> FABRIC_REGISTRIES = List.of("CONFIGURATION_C2S", "CONFIGURATION_S2C", "PLAY_C2S", "PLAY_S2C");
    private static final List<String> FABRIC_SERVER_RECEIVERS = List.of(
            "net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking",
            "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking"
    );
    private static final String PAYLOAD_VERSION = "1";

    /**
     * Prevents instantiation.
     */
    private ClientCompatibilityGameTest() {}

    /**
     * Checks that every command of Atlantis and of the loaded addons has only argument types that every client can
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
     * Checks that no built-in registry has an entry of Atlantis or of a loaded addon. A client of another loader, or a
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
     * Checks the network channels of Atlantis and of the loaded addons. On NeoForge each channel must be optional. On
     * Fabric only {@code atlantis:main} is allowed: Atlantis sends on it only when {@code canSend} says that the client
     * has it. Each other channel needs a sender that checks first, and this test must then list it.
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
     * Checks that {@code atlantis:main} is the only network channel of Atlantis and of the loaded addons, in every
     * phase and direction of the loader.
     *
     * @param helper the helper of the running test
     * @throws ReflectiveOperationException if the channels of the loader cannot be read
     */
    @AtlantisGameTest
    public static void atlantisMainIsTheOnlyChannel(GameTestHelper helper) throws ReflectiveOperationException {
        var namespaces = ClientCompatibilityGameTest.namespaces();
        var loader = ClientCompatibilityGameTest.class.getClassLoader();
        var channels = new TreeSet<String>();
        if (ClientCompatibilityGameTest.exists(NEOFORGE_NETWORK, loader)) {
            for (var registrations : ClientCompatibilityGameTest.neoForgeRegistrations(Class.forName(NEOFORGE_NETWORK, true, loader)).values()) {
                for (var id : registrations.keySet()) {
                    if (namespaces.contains(((ResourceLocation) id).getNamespace())) {
                        channels.add(id.toString());
                    }
                }
            }
        } else if (ClientCompatibilityGameTest.exists(FABRIC_NETWORK, loader)) {
            for (var registry : ClientCompatibilityGameTest.fabricRegistries(Class.forName(FABRIC_NETWORK, true, loader)).values()) {
                for (var id : registry) {
                    if (namespaces.contains(((ResourceLocation) id).getNamespace())) {
                        channels.add(id.toString());
                    }
                }
            }
        } else {
            helper.fail("cannot find the network registry of NeoForge or Fabric");
            return;
        }

        helper.assertValueEqual(List.copyOf(channels), List.of(AtlantisFrame.ID.toString()), "channels of Atlantis and its addons");
        helper.succeed();
    }

    /**
     * Checks that {@code atlantis:main} is registered for the configuration phase and for the game, in both
     * directions. On NeoForge it must be optional, with the fixed payload version {@code "1"}: a version that differs
     * between two NeoForge sides disconnects the client, optional or not. On Fabric it must be in all four payload type
     * registries, and the server must have a receiver for it in both phases, because the receivers are what the server
     * tells the client that it can get.
     *
     * @param helper the helper of the running test
     * @throws ReflectiveOperationException if the channels of the loader cannot be read
     */
    @AtlantisGameTest
    public static void atlantisMainIsOptionalInBothPhases(GameTestHelper helper) throws ReflectiveOperationException {
        var loader = ClientCompatibilityGameTest.class.getClassLoader();
        var problems = new ArrayList<String>();
        if (ClientCompatibilityGameTest.exists(NEOFORGE_NETWORK, loader)) {
            var registrations = ClientCompatibilityGameTest.neoForgeRegistrations(Class.forName(NEOFORGE_NETWORK, true, loader));
            for (var protocol : List.of(ConnectionProtocol.CONFIGURATION, ConnectionProtocol.PLAY)) {
                var registration = registrations.getOrDefault(protocol, Map.of()).get(AtlantisFrame.ID);
                if (registration == null) {
                    problems.add(protocol + ": not registered");
                    continue;
                }

                var type = registration.getClass();
                if (!(boolean) type.getMethod("optional").invoke(registration)) {
                    problems.add(protocol + ": not optional");
                }

                if (!Optional.empty().equals(type.getMethod("flow").invoke(registration))) {
                    problems.add(protocol + ": one direction only");
                }

                var version = type.getMethod("version").invoke(registration);
                if (!PAYLOAD_VERSION.equals(version)) {
                    problems.add(protocol + ": version " + version);
                }
            }
        } else if (ClientCompatibilityGameTest.exists(FABRIC_NETWORK, loader)) {
            for (var entry : ClientCompatibilityGameTest.fabricRegistries(Class.forName(FABRIC_NETWORK, true, loader)).entrySet()) {
                if (!entry.getValue().contains(AtlantisFrame.ID)) {
                    problems.add(entry.getKey() + ": not registered");
                }
            }

            for (var name : FABRIC_SERVER_RECEIVERS) {
                var receivers = (Set<?>) Class.forName(name, true, loader).getMethod("getGlobalReceivers").invoke(null);
                if (!receivers.contains(AtlantisFrame.ID)) {
                    problems.add(name.substring(name.lastIndexOf('.') + 1) + ": no server receiver");
                }
            }
        } else {
            helper.fail("cannot find the network registry of NeoForge or Fabric");
            return;
        }

        helper.assertTrue(problems.isEmpty(), "atlantis:main is not registered as it must be: " + problems);
        helper.succeed();
    }

    /**
     * Gives the namespaces of Atlantis and of the loaded addons.
     *
     * @return the namespaces
     */
    private static Set<String> namespaces() {
        var namespaces = new HashSet<String>();
        namespaces.add(Atlantis.ID);
        for (AddonContainer addon : Trident.addons()) {
            namespaces.add(addon.id());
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
        var required = new ArrayList<String>();
        for (var registrations : ClientCompatibilityGameTest.neoForgeRegistrations(registry).values()) {
            for (var entry : registrations.entrySet()) {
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
     * Finds the Fabric payload types in the namespaces other than {@code atlantis:main}.
     *
     * @param registry the class {@code PayloadTypeRegistryImpl}
     * @param namespaces the namespaces to check
     * @return the IDs of the payload types, with the registry that has each
     * @throws ReflectiveOperationException if the payload types cannot be read
     */
    private static List<String> fabricChannels(Class<?> registry, Set<String> namespaces) throws ReflectiveOperationException {
        var channels = new ArrayList<String>();
        for (var entry : ClientCompatibilityGameTest.fabricRegistries(registry).entrySet()) {
            for (var id : entry.getValue()) {
                if (namespaces.contains(((ResourceLocation) id).getNamespace()) && !AtlantisFrame.ID.equals(id)) {
                    channels.add(entry.getKey() + " " + id);
                }
            }
        }
        return channels;
    }

    /**
     * Reads the NeoForge payload registrations.
     *
     * @param registry the class {@code NetworkRegistry}
     * @return the registrations by protocol, then by ID
     * @throws ReflectiveOperationException if the registrations cannot be read
     */
    private static Map<?, Map<?, ?>> neoForgeRegistrations(Class<?> registry) throws ReflectiveOperationException {
        var field = registry.getDeclaredField("PAYLOAD_REGISTRATIONS");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        var registrations = (Map<?, Map<?, ?>>) field.get(null);
        return registrations;
    }

    /**
     * Reads the IDs of the four Fabric payload type registries.
     *
     * @param registry the class {@code PayloadTypeRegistryImpl}
     * @return the IDs by the name of the registry
     * @throws ReflectiveOperationException if the payload types cannot be read
     */
    private static Map<String, Set<?>> fabricRegistries(Class<?> registry) throws ReflectiveOperationException {
        var types = registry.getDeclaredField("packetTypes");
        types.setAccessible(true);
        var registries = new LinkedHashMap<String, Set<?>>();
        for (var name : FABRIC_REGISTRIES) {
            registries.put(name, ((Map<?, ?>) types.get(registry.getField(name).get(null))).keySet());
        }
        return registries;
    }
}
