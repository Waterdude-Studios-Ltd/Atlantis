package de.waterdu.atlantis.util.item;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * An item of Pixelmon, of Cobblemon or of both, with a vanilla item in its place when the installed mod has none.
 * {@link PokemonItems} holds the items that Atlantis knows, such as {@link PokemonItems#THUNDER_STONE}. Make one that
 * Atlantis does not know with {@link #of(String, String, String)}.
 *
 * <p>The item is found again on each call, so a constant works in a static field and in a config default, before the
 * registries are ready, with either mod, with neither, and in the unit tests of an addon. The id of a mod counts when
 * that mod is installed: Pixelmon first, then Cobblemon. When the registry has items of the mod but not this id, for
 * example after a mod update renamed the item, the fallback takes its place, and Atlantis logs a warning once.
 *
 * <pre>{@code
 * private ConfigurableItemStack displayItem = PokemonItems.THUNDER_STONE.configurable();
 * Button.builder().item(PokemonItems.EJECT_BUTTON.stack());
 * var tradeLeft = PokemonItem.of("pixelmon:trade_holder_left", null, "minecraft:spectral_arrow");
 * }</pre>
 */
public final class PokemonItem {

    private static final Set<String> NAMESPACES_WITH_ITEMS = ConcurrentHashMap.newKeySet();
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    private final @Nullable ResourceLocation pixelmon;
    private final @Nullable ResourceLocation cobblemon;
    private final ResourceLocation fallback;

    /**
     * Creates an item.
     *
     * @param pixelmon the item of Pixelmon, or {@code null} if Pixelmon has none
     * @param cobblemon the item of Cobblemon, or {@code null} if Cobblemon has none
     * @param fallback the vanilla item that takes the place of the mod item
     */
    private PokemonItem(@Nullable ResourceLocation pixelmon, @Nullable ResourceLocation cobblemon, ResourceLocation fallback) {
        this.pixelmon = pixelmon;
        this.cobblemon = cobblemon;
        this.fallback = fallback;
    }

    /**
     * Creates an item that Atlantis does not list in {@link PokemonItems}.
     *
     * @param pixelmon the ID of the item in Pixelmon, such as {@code pixelmon:trade_holder_left}, or {@code null} if
     *     Pixelmon has none
     * @param cobblemon the ID of the item in Cobblemon, or {@code null} if Cobblemon has none
     * @param fallback the ID of the vanilla item that takes the place of the mod item, such as
     *     {@code minecraft:spectral_arrow}
     * @return the item
     * @throws IllegalArgumentException if an ID is not valid, or if both mod IDs are {@code null}
     */
    public static PokemonItem of(@Nullable String pixelmon, @Nullable String cobblemon, String fallback) {
        if (pixelmon == null && cobblemon == null) {
            throw new IllegalArgumentException("A Pokémon item needs the ID of a Pixelmon or a Cobblemon item");
        }

        return new PokemonItem(PokemonItem.parse(pixelmon), PokemonItem.parse(cobblemon), Objects.requireNonNull(PokemonItem.parse(fallback)));
    }

    /**
     * Parses an ID.
     *
     * @param id the ID, or {@code null}
     * @return the ID, or {@code null} if {@code id} is {@code null}
     * @throws IllegalArgumentException if the ID is not valid
     */
    private static @Nullable ResourceLocation parse(@Nullable String id) {
        if (id == null) {
            return null;
        }

        var location = ResourceLocation.tryParse(id);
        if (location == null) {
            throw new IllegalArgumentException("Not a valid item ID: " + id);
        }

        return location;
    }

    /**
     * Gets the ID of the item in Pixelmon.
     *
     * @return the ID, or {@code null} if Pixelmon has none
     */
    public @Nullable String pixelmon() {
        return this.pixelmon == null ? null : this.pixelmon.toString();
    }

    /**
     * Gets the ID of the item in Cobblemon.
     *
     * @return the ID, or {@code null} if Cobblemon has none
     */
    public @Nullable String cobblemon() {
        return this.cobblemon == null ? null : this.cobblemon.toString();
    }

    /**
     * Gets the ID of the vanilla item that takes the place of the mod item.
     *
     * @return the ID
     */
    public String fallback() {
        return this.fallback.toString();
    }

    /**
     * Gets the ID of the item for the installed mods: the Pixelmon ID if Pixelmon is installed and has the item, else
     * the Cobblemon ID if Cobblemon is installed and has the item, else the fallback. Before the items of a mod are
     * registered, the ID of that mod counts when the mod is installed.
     *
     * @return the ID
     */
    public String id() {
        return this.resolve().toString();
    }

    /**
     * Checks if the fallback takes the place of the mod item, because no installed mod has the item.
     *
     * @return {@code true} if {@link #id()} gives the fallback
     */
    public boolean isFallback() {
        return this.resolve() == this.fallback;
    }

    /**
     * Gets the item of {@link #id()}. If that item is not registered, for example in a unit test that marks a mod as
     * installed, gets the fallback item. If the fallback is not registered either, gets air and logs a warning once.
     *
     * @return the item, never {@code null}
     */
    public Item item() {
        var item = ItemUtils.item(this.resolve());
        if (item != null) {
            return item;
        }

        var fallback = ItemUtils.item(this.fallback);
        if (fallback != null) {
            return fallback;
        }

        PokemonItem.warnOnce(this.fallback, "The fallback item {} is not registered, so air takes its place.", this.fallback);
        return Items.AIR;
    }

    /**
     * Creates a stack of one {@link #item()}.
     *
     * @return a new stack
     */
    public ItemStack stack() {
        return new ItemStack(this.item());
    }

    /**
     * Creates a stack of {@link #item()}.
     *
     * @param count the count of the stack
     * @return a new stack
     */
    public ItemStack stack(int count) {
        return new ItemStack(this.item(), count);
    }

    /**
     * Creates a configurable stack of {@link #id()}, for example for the default of a config field. Its string is the
     * ID at the time of the call.
     *
     * @return a new configurable stack
     */
    public ConfigurableItemStack configurable() {
        return ConfigurableItemStack.of(this.id());
    }

    /**
     * Finds the ID for the installed mods. See {@link #id()}.
     *
     * @return the ID of a mod item, or the fallback
     */
    private ResourceLocation resolve() {
        if (this.pixelmon != null && Mods.isPresent(Mods.PIXELMON.modId()) && PokemonItem.isAvailable(this.pixelmon)) {
            return this.pixelmon;
        }

        if (this.cobblemon != null && Mods.isPresent(Mods.COBBLEMON.modId()) && PokemonItem.isAvailable(this.cobblemon)) {
            return this.cobblemon;
        }

        return this.fallback;
    }

    /**
     * Checks if an item of an installed mod can count. It can when it is registered, or when the registry has no item of
     * its mod yet. When the registry has items of its mod but not this one, it logs a warning once.
     *
     * @param id the ID of the item
     * @return {@code false} if the mod has registered its items without this one
     */
    private static boolean isAvailable(ResourceLocation id) {
        var registry = ItemUtils.itemRegistry();
        if (registry.containsKey(id) || !PokemonItem.hasItemsOf(id.getNamespace())) {
            return true;
        }

        PokemonItem.warnOnce(id, "The item {} is not registered, so the fallback takes its place. Update Atlantis, or the addon that names the item.", id);
        return false;
    }

    /**
     * Checks if the item registry has an item of the namespace. A namespace with items is remembered.
     *
     * @param namespace the namespace, such as {@code pixelmon}
     * @return {@code true} if the registry has an item of the namespace
     */
    private static boolean hasItemsOf(String namespace) {
        if (NAMESPACES_WITH_ITEMS.contains(namespace)) {
            return true;
        }

        for (var key : ItemUtils.itemRegistry().keySet()) {
            if (key.getNamespace().equals(namespace)) {
                NAMESPACES_WITH_ITEMS.add(namespace);
                return true;
            }
        }

        return false;
    }

    /**
     * Logs a warning the first time that an ID is missing.
     *
     * @param id the missing ID
     * @param message the message
     * @param args the arguments of the message
     */
    private static void warnOnce(ResourceLocation id, String message, Object... args) {
        if (WARNED.add(id.toString())) {
            AtlantisLogger.warn(message, args);
        }
    }

    /**
     * Checks if {@code obj} is a {@link PokemonItem} with the same three IDs.
     *
     * @param obj the object to compare
     * @return {@code true} if the IDs match
     */
    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }

        return obj instanceof PokemonItem other
                && Objects.equals(this.pixelmon, other.pixelmon)
                && Objects.equals(this.cobblemon, other.cobblemon)
                && this.fallback.equals(other.fallback);
    }

    /**
     * Gets the hash code of the three IDs.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        return Objects.hash(this.pixelmon, this.cobblemon, this.fallback);
    }

    /**
     * Gets the three IDs in the format {@code PokemonItem[pixelmon=…, cobblemon=…, fallback=…]}.
     *
     * @return the text
     */
    @Override
    public String toString() {
        return "PokemonItem[pixelmon=" + this.pixelmon + ", cobblemon=" + this.cobblemon + ", fallback=" + this.fallback + "]";
    }
}
