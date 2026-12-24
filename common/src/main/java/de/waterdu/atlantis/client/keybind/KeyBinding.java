package de.waterdu.atlantis.client.keybind;

import com.mojang.blaze3d.platform.InputConstants;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionResult;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.function.Consumer;

/**
 * Holds one key binding of an addon. Get it from {@link KeyBindings#register(String, int)}. The loader shows it in the
 * Controls screen under its {@link #mappingName()} and {@link #category()}, which are translation keys, and keeps the
 * key that the player sets in {@code options.txt}. Until Atlantis can give addon resources to the game, the Controls
 * screen shows these keys as they are.
 * <p>
 * A key binding cannot be removed, because the game keeps its mappings for the whole session. Thus an addon with key
 * bindings needs a restart of the game to change on a client, as every addon with a client part does. The teardown of
 * the addon removes only its {@link #onPress} listeners.
 */
public final class KeyBinding {

    private final String addonId;
    private final String name;
    private final String category;
    private final int defaultKey;
    private final Key<UEvent<KeyPressedPayload>> event;
    private volatile @Nullable KeyMapping mapping;

    /**
     * Creates a key binding without a mapping.
     *
     * @param addonId the ID of the addon that owns the binding
     * @param name the name of the binding in the addon
     * @param defaultKey the GLFW key code of the default key
     * @param category the translation key of the category
     */
    @ApiStatus.Internal
    public KeyBinding(String addonId, String name, int defaultKey, String category) {
        this.addonId = addonId;
        this.name = name;
        this.category = category;
        this.defaultKey = defaultKey;
        this.event = Key.of(addonId, "key/" + name);
    }

    /**
     * @return the ID of the addon that owns the binding
     */
    public String addonId() {
        return this.addonId;
    }

    /**
     * @return the name of the binding in the addon
     */
    public String name() {
        return this.name;
    }

    /**
     * Gets the name of the mapping, {@code key.<addon id>.<name>}. It is the translation key of the binding and the
     * name of its line in {@code options.txt}, {@code key_key.<addon id>.<name>}.
     *
     * @return the name of the mapping
     */
    public String mappingName() {
        return KeyBinding.mappingName(this.addonId, this.name);
    }

    /**
     * @return the translation key of the category, {@code key.categories.<addon id>} if the addon did not choose one
     */
    public String category() {
        return this.category;
    }

    /**
     * @return the GLFW key code of the default key
     */
    public int defaultKey() {
        return this.defaultKey;
    }

    /**
     * Gets the key of the press event of this binding, {@code <addon id>:key/<name>}. Listen to it with
     * {@link #onPress}, or with {@code ClientMods.client().event(binding.event())}.
     *
     * @return the key of the press event
     */
    public Key<UEvent<KeyPressedPayload>> event() {
        return this.event;
    }

    /**
     * Gets the mapping of the game. Fabric creates it when the addon registers the binding. NeoForge creates it in
     * {@code RegisterKeyMappingsEvent}, after the {@code @Addon.Client} methods ran.
     *
     * @return the mapping, or {@code null} if the loader did not create it yet
     */
    public @Nullable KeyMapping mapping() {
        return this.mapping;
    }

    /**
     * Adds a listener to the press event of this binding. The listener runs on the client main thread at the end of
     * the client tick, once for each click of the key. If an addon adds the listener, the listener belongs to the
     * addon, and the teardown of the addon removes it.
     *
     * @param handler the handler to call for each press
     * @return this binding
     */
    public KeyBinding onPress(Consumer<KeyPressedPayload> handler) {
        ListenerEvent.of(this.event).listen(payload -> {
            handler.accept(payload);
            return InteractionResult.PASS;
        });
        return this;
    }

    /**
     * Creates the mapping of the game for this binding. Only the client delegate of a loader calls it, once, on the
     * client main thread, because the game keeps its mappings in maps that are not thread-safe.
     *
     * @return the new mapping, which the loader must register
     * @throws IllegalStateException if the mapping exists already
     */
    @ApiStatus.Internal
    public synchronized KeyMapping createMapping() {
        if (this.mapping != null) {
            throw new IllegalStateException("The key binding " + this.mappingName() + " already has a mapping.");
        }

        var created = new KeyMapping(this.mappingName(), InputConstants.Type.KEYSYM, this.defaultKey, this.category);
        this.mapping = created;
        return created;
    }

    /**
     * Emits the press event once for each click of the key since the last call. It does nothing if the mapping does
     * not exist yet.
     *
     * @param minecraft the client
     */
    void firePresses(Minecraft minecraft) {
        var current = this.mapping;
        if (current == null) {
            return;
        }

        while (current.consumeClick()) {
            ListenerEvent.of(this.event).emit(new KeyPressedPayload(this, minecraft));
        }
    }

    /**
     * Gets the name of the mapping of a binding.
     *
     * @param addonId the ID of the addon
     * @param name the name of the binding in the addon
     * @return {@code key.<addon id>.<name>}
     */
    static String mappingName(String addonId, String name) {
        return "key." + addonId + "." + name;
    }

    /**
     * @return the mapping name of the binding
     */
    @Override
    public String toString() {
        return this.mappingName();
    }
}
