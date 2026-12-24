package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Holds the buttons that an addon adds to a settings page or a list page, such as a "Delete" button in the action row,
 * and gives them to the page after its own buttons.
 */
final class PageControls {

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
     * Collects the buttons of the addon, but holds them back until {@link #release()}. A button that the addon collects
     * later goes to the page when it is ready.
     *
     * @param target the collector of the page
     * @param adder adds the buttons of the addon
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
     * Gives the buttons of the addon to the page, after its own buttons, so that they win where they share a slot.
     */
    void release() {
        this.target.collect(this.buttons);
    }
}
