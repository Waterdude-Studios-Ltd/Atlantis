package de.waterdu.robotpixelmon.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import com.pixelmonmod.pixelmon.api.storage.PokemonStorage;
import com.pixelmonmod.pixelmon.client.gui.EvolveScreen;
import com.pixelmonmod.pixelmon.client.gui.inventory.InventoryPixelmon;
import com.pixelmonmod.pixelmon.client.gui.inventory.InventoryPixelmonBase;
import com.pixelmonmod.pixelmon.client.gui.inventory.SlotInventoryPixelmon;
import com.pixelmonmod.pixelmon.client.gui.pc.PCMode;
import com.pixelmonmod.pixelmon.client.gui.pc.PCScreen;
import com.pixelmonmod.pixelmon.client.gui.pc.PCToolbar;
import com.pixelmonmod.pixelmon.client.storage.ClientStorageManager;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.robot.Names;
import de.waterdu.robot.client.RobotEyes;
import de.waterdu.robot.client.ScreenReader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * Reads the inventory and the PC of Pixelmon. A field that Pixelmon does not show to other classes is read by its name, so a
 * new version of Pixelmon that renames it fails with that name.
 */
public final class PixelmonScreens implements ScreenReader {

    private static final int STEP = 4;
    private static @Nullable Screen evolving;

    /**
     * Only {@link #client()} makes a reader.
     */
    private PixelmonScreens() {}

    /**
     * Gives the reader to the robot.
     */
    @Addon.Client
    static void client() {
        RobotEyes.add(new PixelmonScreens());
    }

    /**
     * Adds the party, the open PC with the mode of its screen, and the state of an evolution.
     *
     * @param state the state of the client
     */
    @Override
    public void describe(JsonObject state) {
        state.add("party", PixelmonScreens.describe(ClientStorageManager.party()));
        state.addProperty("evolution", PixelmonScreens.evolution());
        var pc = ClientStorageManager.openPC();
        if (Minecraft.getInstance().screen instanceof PCScreen screen && pc != null) {
            state.add("pc", PixelmonScreens.describe(pc));
            state.addProperty("mode", PixelmonScreens.<String>read(PixelmonScreens.<PCMode>read(screen, "pcMode"), "name"));
        }
    }

    /**
     * Tells how far the open screen of an evolution is. The screen opens before the client knows the stage of the evolution, so
     * an evolution without a stage is over only if this screen showed one before, or if the screen wants to close.
     *
     * @return {@code running}, {@code over} when a click closes the screen, or an empty text without such a screen
     */
    private static String evolution() {
        if (!(Minecraft.getInstance().screen instanceof EvolveScreen screen)) {
            evolving = null;
            return "";
        }

        if (EvolveScreen.currentPokemon != null && EvolveScreen.currentPokemon.isEvolving()) {
            evolving = screen;
            return "running";
        }

        return evolving == screen || PixelmonScreens.<Boolean>read(screen, "evolutionScreenToBeClosed") ? "over" : "running";
    }

    /**
     * Describes the Pokémon of a storage.
     *
     * @param storage the storage
     * @return the name and the held item of each one
     */
    private static JsonArray describe(PokemonStorage storage) {
        var described = new JsonArray();
        for (var pokemon : storage.getAllNonNull()) {
            var entry = new JsonObject();
            entry.addProperty("name", PixelmonScreens.name(pokemon));
            entry.addProperty("holds", Names.of(pokemon.getHeldItem()));
            described.add(entry);
        }
        return described;
    }

    /**
     * Gets the name of the species of a Pokémon.
     *
     * @param pokemon the Pokémon
     * @return the name
     */
    private static String name(Pokemon pokemon) {
        return pokemon.getSpecies().getName();
    }

    /**
     * Finds a held item slot of the inventory, a Pokémon of the PC, or the button for the mode of the PC.
     *
     * @param screen the screen
     * @param thing {@code held item slot}, {@code Pokémon} or {@code mode button}
     * @param of the name of the Pokémon
     * @return the center, or {@code null} if it is not there
     */
    @Override
    public @Nullable Spot find(Screen screen, String thing, String of) {
        if (screen instanceof InventoryPixelmonBase && thing.equals("held item slot")) {
            return PixelmonScreens.heldItemSlot(screen, of);
        }

        if (screen instanceof PCScreen pc && thing.equals("Pokémon")) {
            return PixelmonScreens.pokemon(pc, of);
        }

        if (screen instanceof PCScreen pc && thing.equals("mode button")) {
            PCToolbar toolbar = PixelmonScreens.read(pc, "toolbar");
            Map<PCToolbar.ToolbarButtons, AbstractWidget> buttons = PixelmonScreens.read(toolbar, "buttons");
            return RobotEyes.center(buttons.get(PCToolbar.ToolbarButtons.CycleMode));
        }

        return null;
    }

    /**
     * Finds the held item slot that an inventory draws next to a Pokémon. After a click on such a slot, the inventory
     * ignores the clicks of some ticks. In that time, no slot is found.
     *
     * @param screen the inventory
     * @param name the name of the Pokémon
     * @return the center, or {@code null} if the party does not have it
     */
    private static @Nullable Spot heldItemSlot(Screen screen, String name) {
        InventoryPixelmon<?> overlay = PixelmonScreens.read(screen, "inventory");
        if (PixelmonScreens.<Integer>read(overlay, "ticksTillClick") > 0) {
            return null;
        }

        SlotInventoryPixelmon[] slots = PixelmonScreens.read(overlay, "pixelmonSlots");
        for (var slot : slots) {
            var pokemon = slot == null ? null : ClientStorageManager.party().get(slot.position);
            if (pokemon != null && PixelmonScreens.name(pokemon).equals(name)) {
                var area = slot.getHeldItemBounds();
                return new Spot(area.getCenterX(), area.getCenterY());
            }
        }
        return null;
    }

    /**
     * Finds a Pokémon in the open box or in the party of a PC. It asks the screen which Pokémon is at a position, as the
     * screen itself does at a click, and gives the middle of its area.
     *
     * @param screen the screen of the PC
     * @param name the name of the Pokémon
     * @return the center, or {@code null} if the screen does not show it
     */
    private static @Nullable Spot pokemon(PCScreen screen, String name) {
        var left = Double.MAX_VALUE;
        var right = 0.0;
        var top = Double.MAX_VALUE;
        var bottom = 0.0;
        for (var x = 0; x < screen.width; x += STEP) {
            for (var y = 0; y < screen.height; y += STEP) {
                var position = screen.getPosAt(x, y);
                if (position == null) {
                    continue;
                }

                var pokemon = position.box < 0 ? ClientStorageManager.party().get(position) : ClientStorageManager.openPC().get(position);
                if (pokemon != null && PixelmonScreens.name(pokemon).equals(name)) {
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = Math.min(top, y);
                    bottom = Math.max(bottom, y);
                }
            }
        }
        return right == 0 ? null : new Spot((left + right) / 2, (top + bottom) / 2);
    }

    /**
     * Reads a field that other classes cannot see.
     *
     * @param owner the object
     * @param name the name of the field
     * @param <T> the type of the value
     * @return the value
     * @throws IllegalStateException if this version of Pixelmon has no such field
     */
    @SuppressWarnings("unchecked")
    private static <T> T read(Object owner, String name) {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                var field = type.getDeclaredField(name);
                field.setAccessible(true);
                return (T) field.get(owner);
            } catch (NoSuchFieldException e) {
                continue;
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalStateException(owner.getClass().getName() + " has no field '" + name + "'. Is this another version of Pixelmon?");
    }
}
