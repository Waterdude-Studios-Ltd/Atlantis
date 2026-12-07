package de.waterdu.atlantis.util.item;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

/**
 * Picks items for the installed Pokémon mod. Pixelmon and Cobblemon name many items differently, and some items
 * exist in only one of them. When both are installed, Pixelmon counts.
 */
public final class PokemonItems {

    /**
     * Prevents instantiation.
     */
    private PokemonItems() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks if Pixelmon is installed.
     *
     * @return {@code true} if Pixelmon is installed
     */
    public static boolean isPixelmon() {
        return Mods.isPresent(Mods.PIXELMON.modId());
    }

    /**
     * Checks if Cobblemon is the installed Pokémon mod.
     *
     * @return {@code true} if Cobblemon is installed and Pixelmon is not
     */
    public static boolean isCobblemon() {
        return !PokemonItems.isPixelmon() && Mods.isPresent(Mods.COBBLEMON.modId());
    }

    /**
     * Gets the namespace of the installed Pokémon mod.
     *
     * @return the namespace of the installed Pokémon mod, or {@code minecraft} when there is none
     */
    public static String namespace() {
        if (PokemonItems.isPixelmon()) {
            return Mods.PIXELMON.modId();
        }

        return PokemonItems.isCobblemon() ? Mods.COBBLEMON.modId() : "minecraft";
    }

    /**
     * Picks the item ID for the installed mod.
     *
     * @param pixelmon the item of Pixelmon, or {@code null} if Pixelmon has none
     * @param cobblemon the item of Cobblemon, or {@code null} if Cobblemon has none
     * @param vanilla the item when the installed mod has none
     * @return the item ID
     */
    public static String id(@Nullable String pixelmon, @Nullable String cobblemon, String vanilla) {
        if (pixelmon != null && PokemonItems.isPixelmon()) {
            return pixelmon;
        }

        if (cobblemon != null && PokemonItems.isCobblemon()) {
            return cobblemon;
        }

        return vanilla;
    }

    /**
     * Picks the item for the installed mod. See {@link #id(String, String, String)}.
     *
     * @param pixelmon the item of Pixelmon, or {@code null} if Pixelmon has none
     * @param cobblemon the item of Cobblemon, or {@code null} if Cobblemon has none
     * @param vanilla the item when the installed mod has none
     * @return the item
     */
    public static ConfigurableItemStack pick(@Nullable String pixelmon, @Nullable String cobblemon, String vanilla) {
        return ConfigurableItemStack.of(PokemonItems.id(pixelmon, cobblemon, vanilla));
    }

    /**
     * Picks an item that both mods have under the same path, such as {@code rare_candy}.
     *
     * @param path the path of the item in both mods
     * @param vanilla the item when no Pokémon mod is installed
     * @return the item
     */
    public static ConfigurableItemStack shared(String path, String vanilla) {
        return PokemonItems.pick(Mods.PIXELMON.modId() + ":" + path, Mods.COBBLEMON.modId() + ":" + path, vanilla);
    }
}
