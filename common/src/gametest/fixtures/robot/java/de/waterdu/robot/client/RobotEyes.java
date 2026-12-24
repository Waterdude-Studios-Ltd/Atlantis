package de.waterdu.robot.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.robot.Names;
import de.waterdu.robot.client.mixin.AbstractContainerScreenAccessor;
import de.waterdu.robot.client.mixin.ChatComponentAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Tells what the client shows, and where. It reads the screens of Minecraft itself, and asks the readers of the mods for
 * theirs. Call it on the main thread.
 */
public final class RobotEyes {

    private static final List<ScreenReader> READERS = new ArrayList<>();

    private RobotEyes() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Adds the reader of a mod.
     *
     * @param reader the reader
     */
    public static void add(ScreenReader reader) {
        READERS.add(reader);
    }

    /**
     * Describes what the player sees.
     *
     * @return the screen, and in a world the cursor, the inventory, the buttons of a page, the chat, and what the readers of
     *     the mods add
     */
    static JsonObject state() {
        var minecraft = Minecraft.getInstance();
        var state = new JsonObject();
        var screen = minecraft.screen;
        state.addProperty("screen", screen == null ? "" : screen.getClass().getSimpleName());
        state.addProperty("title", screen == null ? "" : screen.getTitle().getString());
        state.addProperty("loading", minecraft.getOverlay() != null);
        state.addProperty("disconnected", screen instanceof DisconnectedScreen ? screen.getNarrationMessage().getString() : "");
        state.addProperty("frames per second", minecraft.getFps());

        var player = minecraft.player;
        state.addProperty("inWorld", player != null && minecraft.level != null);
        if (player != null) {
            RobotEyes.describe(player, state);
            READERS.forEach(reader -> reader.describe(state));
        }

        return state;
    }

    /**
     * Describes a player in a world.
     *
     * @param player the player
     * @param state takes the description
     */
    private static void describe(LocalPlayer player, JsonObject state) {
        state.addProperty("creative", player.isCreative());
        state.addProperty("cursor", Names.withCount(player.containerMenu.getCarried()));
        state.addProperty("hand", Names.of(player.getMainHandItem()));
        state.add("inventory", Names.count(player.getInventory()));

        var buttons = new JsonObject();
        var places = new JsonArray();
        for (var slot : player.containerMenu.slots) {
            if (slot.container != player.getInventory() && slot.hasItem()) {
                buttons.addProperty(Names.of(slot.getItem()), slot.getItem().getHoverName().getString());
                places.add(Names.withCount(slot.getItem()) + " in slot " + slot.index);
            }
        }
        state.add("buttons", buttons);
        state.add("places", places);

        var chat = new JsonArray();
        ((ChatComponentAccessor) Minecraft.getInstance().gui.getChat()).robot$allMessages().forEach(message -> chat.add(message.content().getString()));
        state.add("chat", chat);
    }

    /**
     * Finds something on the open screen.
     *
     * @param thing the kind of the thing: {@code item} for a slot with an item, {@code button} for a widget with a text,
     *     or a kind that a reader of a mod knows
     * @param of the name that tells which one
     * @return its center, or {@code null} if the screen does not show it, or shows it but takes no click there yet
     */
    static ScreenReader.@Nullable Spot find(String thing, String of) {
        var screen = Minecraft.getInstance().screen;
        if (screen == null) {
            return null;
        }

        var spot = RobotEyes.findInVanilla(screen, thing, of);
        for (var reader : READERS) {
            spot = spot == null ? reader.find(screen, thing, of) : spot;
        }
        return spot;
    }

    /**
     * Finds something that each screen of Minecraft can have.
     *
     * @param screen the screen
     * @param thing the kind of the thing
     * @param of the name that tells which one
     * @return its center, or {@code null} if it is not there
     */
    private static ScreenReader.@Nullable Spot findInVanilla(Screen screen, String thing, String of) {
        if (thing.equals("button")) {
            return screen.children().stream()
                    .filter(child -> child instanceof AbstractWidget widget && widget.visible && widget.getMessage().getString().equals(of))
                    .map(child -> RobotEyes.center((AbstractWidget) child))
                    .findFirst()
                    .orElse(null);
        }

        if (!(screen instanceof AbstractContainerScreen<?> container) || !thing.equals("item")) {
            return null;
        }

        var place = (AbstractContainerScreenAccessor) container;
        for (var slot : container.getMenu().slots) {
            if (slot.isActive() && Names.of(slot.getItem()).equals(of)) {
                return new ScreenReader.Spot(place.robot$leftPos() + slot.x + 8, place.robot$topPos() + slot.y + 8);
            }
        }
        return null;
    }

    /**
     * Gets the center of a widget.
     *
     * @param widget the widget
     * @return the center
     */
    public static ScreenReader.Spot center(AbstractWidget widget) {
        return new ScreenReader.Spot(widget.getX() + widget.getWidth() / 2.0, widget.getY() + widget.getHeight() / 2.0);
    }
}
