package de.waterdu.atlantis.client.keybind;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.client.AtlantisClient;
import de.waterdu.atlantis.client.ClientDelegate;
import de.waterdu.atlantis.client.ClientMods;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Registers the key bindings of addons in a loader-neutral way. An addon registers its bindings only in its
 * {@link Addon.Client} method, on the thread of that method; a registration at another time or on another thread
 * fails at once. The calls are thread-safe, because on NeoForge that method runs on a mod loading worker thread. Each
 * binding shows in the Controls screen, keeps the key that the player sets, and fires its own press event, which
 * {@link KeyBinding#onPress} listens to.
 * <p>
 * On Fabric the binding goes to the game at once. On NeoForge Atlantis records it, and creates and registers its
 * mapping in {@code RegisterKeyMappingsEvent}, on the client main thread. The bindings stay until the game stops; see
 * {@link KeyBinding}. A dedicated server never loads this class.
 */
public final class KeyBindings {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

    private static final Map<String, KeyBinding> BINDINGS = new LinkedHashMap<>();
    private static volatile List<KeyBinding> snapshot = List.of();
    private static final ThreadLocal<String> REGISTERING = new ThreadLocal<>();

    private KeyBindings() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Registers a key binding of the calling addon in the category {@code key.categories.<addon id>}. The name of
     * its mapping is {@code key.<addon id>.<name>}.
     *
     * @param name the name of the binding in the addon: lowercase letters, digits and underscores, starting with a
     *     letter
     * @param defaultKey the GLFW key code of the default key, such as {@code GLFW.GLFW_KEY_K}, or
     *     {@code GLFW.GLFW_KEY_UNKNOWN} for no key
     * @return the key binding
     * @throws IllegalStateException if no addon calls it, if it is not called in the {@link Addon.Client} method of the
     *     addon, if the name is not valid, or if the addon has a binding with that name already
     */
    public static KeyBinding register(String name, int defaultKey) {
        return KeyBindings.record(name, defaultKey, null);
    }

    /**
     * Registers a key binding of the calling addon in a category. The name of its mapping is
     * {@code key.<addon id>.<name>}.
     *
     * @param name the name of the binding in the addon: lowercase letters, digits and underscores, starting with a
     *     letter
     * @param defaultKey the GLFW key code of the default key, such as {@code GLFW.GLFW_KEY_K}, or
     *     {@code GLFW.GLFW_KEY_UNKNOWN} for no key
     * @param category the translation key of the category, such as {@code key.categories.misc}
     * @return the key binding
     * @throws IllegalStateException if no addon calls it, if it is not called in the {@link Addon.Client} method of the
     *     addon, if the name or the category is not valid, or if the addon has a binding with that name already
     */
    public static KeyBinding register(String name, int defaultKey, String category) {
        return KeyBindings.record(name, defaultKey, category);
    }

    /**
     * Gets the key bindings of an addon.
     *
     * @param addonId the ID of the addon
     * @return the bindings of the addon, in the order of registration
     */
    public static List<KeyBinding> of(String addonId) {
        var bindings = new ArrayList<KeyBinding>();
        for (var binding : snapshot) {
            if (binding.addonId().equals(addonId)) {
                bindings.add(binding);
            }
        }

        return List.copyOf(bindings);
    }

    /**
     * Records a key binding of the calling addon and gives it to the client delegate.
     *
     * @param name the name of the binding in the addon
     * @param defaultKey the GLFW key code of the default key
     * @param category the translation key of the category, or {@code null} for {@code key.categories.<addon id>}
     * @return the key binding
     * @throws IllegalStateException if the registration is refused
     */
    private static KeyBinding record(String name, int defaultKey, @Nullable String category) {
        var addonId = AddonOwnership.callerAddon();
        if (addonId == null) {
            throw new IllegalStateException("Only an addon can register a key binding, in its @Addon.Client method. The key binding " + name + " has no addon.");
        }

        if (!NAME.matcher(name).matches()) {
            throw new IllegalStateException("Addon " + addonId + " cannot register the key binding \"" + name + "\": use only lowercase letters, digits and underscores, and start with a letter.");
        }

        var mappingName = KeyBinding.mappingName(addonId, name);
        if (category != null && category.isBlank()) {
            throw new IllegalStateException("Addon " + addonId + " cannot register the key binding " + mappingName + " with a blank category.");
        }

        synchronized (KeyBindings.class) {
            if (!addonId.equals(REGISTERING.get())) {
                throw new IllegalStateException("Addon " + addonId + " cannot register the key binding " + mappingName + " now. Register key bindings only in the @Addon.Client method of the addon.");
            }

            if (BINDINGS.containsKey(mappingName)) {
                throw new IllegalStateException("Addon " + addonId + " already registered the key binding " + mappingName + ".");
            }

            var binding = new KeyBinding(addonId, name, defaultKey, category == null ? "key.categories." + addonId : category);
            ClientMods.client().registerKeyMapping(binding);
            BINDINGS.put(mappingName, binding);
            snapshot = List.copyOf(BINDINGS.values());
            return binding;
        }
    }

    /**
     * Runs the {@link Addon.Client} method of an addon. Only while it runs, only on this thread and only for this addon
     * does {@link #register} accept a key binding. {@link AtlantisClient#start(ClientDelegate)} calls it for each addon.
     *
     * @param addonId the ID of the addon
     * @param entryPoint calls the method
     */
    @ApiStatus.Internal
    public static void runEntryPoint(String addonId, Runnable entryPoint) {
        REGISTERING.set(addonId);
        try {
            entryPoint.run();
        } finally {
            REGISTERING.remove();
        }
    }

    /**
     * Creates the mapping of each binding and registers it. A binding whose mapping cannot be created or registered is
     * logged as an error, and the others still get their mappings. NeoForge calls it in
     * {@code RegisterKeyMappingsEvent}, on the client main thread.
     *
     * @param bindings the key bindings
     * @param registrar registers a mapping with the loader
     */
    @ApiStatus.Internal
    public static void createMappings(List<KeyBinding> bindings, Consumer<KeyMapping> registrar) {
        for (var binding : bindings) {
            try {
                registrar.accept(binding.createMapping());
            } catch (RuntimeException e) {
                TridentLogger.error("Failed to register the key binding " + binding.mappingName() + " of addon " + binding.addonId(), e);
            }
        }
    }

    /**
     * Logs the registered bindings. {@link AtlantisClient#start(ClientDelegate)} calls it after the
     * {@link Addon.Client} methods ran.
     */
    @ApiStatus.Internal
    public static synchronized void logRegistered() {
        if (!BINDINGS.isEmpty()) {
            TridentLogger.info("Registered {} key {}: {}", BINDINGS.size(), BINDINGS.size() == 1 ? "binding" : "bindings", String.join(", ", BINDINGS.keySet()));
        }
    }

    /**
     * Emits the press event of each key binding once for each click of its key since the last call.
     * {@link ClientDelegate#onClientTickPost(Minecraft)} calls it at the end of each client tick, on the client main
     * thread.
     *
     * @param minecraft the client
     */
    @ApiStatus.Internal
    public static void firePresses(Minecraft minecraft) {
        for (var binding : snapshot) {
            binding.firePresses(minecraft);
        }
    }

    /**
     * Removes all key bindings. Use only in tests.
     */
    @VisibleForTesting
    public static synchronized void resetForTesting() {
        BINDINGS.clear();
        snapshot = List.of();
    }
}
