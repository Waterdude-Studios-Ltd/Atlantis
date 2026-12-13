package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.Navigation;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Holds the buttons that a Tine adds to a settings page or a list page, such as a "Delete" button. A button in the
 * action row or on the navigation bar keeps its place. A button at an index in the chest rows, as the last chest row
 * of the pages before 9.4.0, also keeps its index: the content then ends above its row, so that no setting or entry
 * hides behind it.
 */
final class PageControls {

    private static final int COLUMNS = 9;

    private final List<Button> buttons = new ArrayList<>();
    private final ButtonCollector target;

    /**
     * Creates the controls.
     *
     * @param target the collector of the page
     */
    private PageControls(ButtonCollector target) {
        this.target = target;
    }

    /**
     * Collects the buttons of the Tine, but holds them back until {@link #release()}. A button that the Tine collects
     * later goes to the page when it is ready.
     *
     * @param target the collector of the page
     * @param adder adds the buttons of the Tine
     * @return the controls
     */
    static PageControls of(ButtonCollector target, Consumer<ButtonCollector> adder) {
        var controls = new PageControls(target);
        var released = new AtomicBoolean(false);
        var collector = ButtonCollector.of(button -> {
            if (released.get()) {
                target.collect(button);
            } else {
                controls.buttons.add(button);
            }
        });
        adder.accept(collector);
        released.set(true);
        collector.unlock();
        return controls;
    }

    /**
     * Gets the slots that the content of the page may use: the content slots of the navigation, or fewer, so that the
     * content ends above the first chest row that holds a button of the Tine. A button in the first row does not
     * count.
     *
     * @param navigation the places of the page
     * @return the number of slots, a multiple of 9 and at least 9
     */
    int contentSlots(Navigation navigation) {
        var slots = navigation.contentSlots();
        for (var button : this.buttons) {
            var index = button.index();
            if (index >= COLUMNS && index < slots) {
                slots = index / COLUMNS * COLUMNS;
            }
        }

        return Math.max(COLUMNS, slots);
    }

    /**
     * Gives the buttons of the Tine to the page, after its own buttons, so that they win where they share a slot.
     */
    void release() {
        this.target.collect(this.buttons);
    }
}
