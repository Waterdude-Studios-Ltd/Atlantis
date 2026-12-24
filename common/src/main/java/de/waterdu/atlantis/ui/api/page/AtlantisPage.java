package de.waterdu.atlantis.ui.api.page;

import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.button.Click;
import de.waterdu.atlantis.util.entity.PlayerReference;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * A {@link Page} made with a {@link Builder} instead of a subclass.
 */
public class AtlantisPage implements Page {

    private final Set<Button> buttons = new HashSet<>();
    private final List<Function<PlayerReference, Button>> buttonFuncs = new ArrayList<>();
    private final Map<Integer, BiConsumer<PlayerReference, Click>> onButtonClickActions = new HashMap<>();

    private boolean allowExit = true;
    private Function<PlayerReference, Boolean> allowExitFunc = null;

    private Integer rows = null;
    private Function<PlayerReference, Integer> rowsFunc = null;

    private String displayName = null;
    private Function<PlayerReference, String> displayNameFunc = null;

    private PageOptions options = PageOptions.defaults();

    /**
     * Creates a builder for a new page.
     *
     * @return the builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Builds an {@link AtlantisPage}. Each method changes the same page and returns this builder.
     */
    public static class Builder {

        private final AtlantisPage page;

        /**
         * Creates a builder for a new page.
         */
        public Builder() {
            this.page = new AtlantisPage();
        }

        /**
         * Adds a button to the page for every player.
         *
         * @param button the button
         * @return this builder
         */
        public Builder addButton(Button button) {
            this.page.buttons.add(button);
            return this;
        }

        /**
         * Adds a button that the function makes for each player.
         *
         * @param function makes the button for a player
         * @return this builder
         */
        public Builder addButton(Function<PlayerReference, Button> function) {
            this.page.buttonFuncs.add(function);
            return this;
        }

        /**
         * @param index the slot index of the button
         * @param consumer runs on the server thread
         */
        public Builder addButtonAction(int index, BiConsumer<PlayerReference, Click> consumer) {
            this.page.onButtonClickActions.put(index, consumer);
            return this;
        }

        /**
         * @param allowExit false opens the page again when the player closes it
         */
        public Builder allowExit(boolean allowExit) {
            this.page.allowExit = allowExit;
            return this;
        }

        /**
         * Takes priority over {@link #allowExit(boolean)}.
         */
        public Builder allowExit(Function<PlayerReference, Boolean> function) {
            this.page.allowExitFunc = function;
            return this;
        }

        /**
         * Sets the number of rows. It replaces the rows of {@link #setPageOptions(PageOptions)}.
         *
         * @param rows the number of rows
         * @return this builder
         */
        public Builder setRows(int rows) {
            this.page.rows = rows;
            return this;
        }

        /**
         * Sets a function that gets the number of rows for each player. It takes priority over
         * {@link #setRows(int)} and replaces the rows of {@link #setPageOptions(PageOptions)}.
         *
         * @param function gets the number of rows for a player
         * @return this builder
         */
        public Builder setRows(Function<PlayerReference, Integer> function) {
            this.page.rowsFunc = function;
            return this;
        }

        /**
         * Sets the display name. It replaces the title of {@link #setPageOptions(PageOptions)}.
         *
         * @param displayName the display name
         * @return this builder
         */
        public Builder setDisplayName(String displayName) {
            this.page.displayName = displayName;
            return this;
        }

        /**
         * Sets a function that gets the display name for each player. It takes priority over
         * {@link #setDisplayName(String)} and replaces the title of {@link #setPageOptions(PageOptions)}.
         *
         * @param function gets the display name for a player
         * @return this builder
         */
        public Builder setDisplayName(Function<PlayerReference, String> function) {
            this.page.displayNameFunc = function;
            return this;
        }

        /**
         * Sets the options of the page. The default is {@link PageOptions#defaults()}.
         *
         * @param options the page options
         * @return this builder
         */
        public Builder setPageOptions(PageOptions options) {
            this.page.options = options;
            return this;
        }

        /**
         * Gets the page. Later calls to this builder still change the same page.
         *
         * @return the page
         */
        public AtlantisPage build() {
            return this.page;
        }
    }

    /**
     * Creates an empty page. Use {@link #builder()} instead.
     */
    private AtlantisPage() {

    }

    /**
     * Gets the options from {@link Builder#setPageOptions(PageOptions)}, with the rows and the display name of the
     * builder if they are set.
     *
     * @param player the player that views the page
     * @return the page options
     */
    @Override
    public PageOptions options(PlayerReference player) {
        var rows = this.rowsFunc != null ? this.rowsFunc.apply(player) : this.rows;
        var displayName = this.displayNameFunc != null ? this.displayNameFunc.apply(player) : this.displayName;
        if (rows == null && displayName == null) {
            return this.options;
        }

        var builder = this.options.toBuilder();
        if (rows != null) {
            builder.rows(rows);
        }

        if (displayName != null) {
            builder.title(displayName);
        }

        return builder.build();
    }

    /**
     * Adds the buttons of {@link Builder#addButton(Button)}, then the buttons that the functions of
     * {@link Builder#addButton(Function)} make for the player.
     *
     * @param player the player that views the page
     * @param collector the collector of the buttons
     */
    @Override
    public void addButtons(PlayerReference player, ButtonCollector collector) {
        collector.collect(this.buttons);

        for (var function : this.buttonFuncs) {
            collector.collect(function.apply(player));
        }
    }

    /**
     * Runs the action for the clicked slot, if there is one.
     *
     * @param player the player that clicked
     * @param index the index of the clicked slot
     * @param click the click
     */
    @Override
    public void onButtonClick(PlayerReference player, int index, Click click) {
        var consumer = this.onButtonClickActions.get(index);
        if (consumer != null) {
            consumer.accept(player, click);
        }
    }

    /**
     * Checks if the player may close the page. The function from {@link Builder#allowExit(Function)} takes
     * priority over the value from {@link Builder#allowExit(boolean)}.
     *
     * @param player the player that closes the page
     * @return {@code true} if the page closes, {@code false} if it opens again
     */
    @Override
    public boolean onClose(PlayerReference player) {
        return this.allowExitFunc != null ? this.allowExitFunc.apply(player) : this.allowExit;
    }
}
