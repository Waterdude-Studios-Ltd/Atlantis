package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Navigation;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.EditorButtons;
import de.waterdu.atlantis.ui.editor.EditorFields;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.TextUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * A page with one button for each setting. An addon adds each setting in one line in {@link #addFields}, and the page
 * lays the buttons out in order, with {@link EditorFields#gap()}, {@link EditorFields#newRow()} and
 * {@link EditorFields#row}. A click on a setting opens the kit page that edits it, and "Go Back" on that page returns
 * to the same page of the settings.
 *
 * <p>Keep a page at about a dozen settings: put the settings in {@link EditorFields#group groups}, one for each thing
 * that an admin wants to do, with the most used first. A page with more settings than its slots goes on more pages,
 * which is a sign that it needs groups.
 *
 * <p>Every chest row holds settings. The previous page button, "Go Back" and the next page button are on the
 * navigation bar below the chest, and the actions of the page, such as "Delete", in the action row
 * ({@link #addControls}, {@link Navigation}).
 *
 * <pre>{@code
 * public final class SettingsEditor extends SettingsPage {
 *
 *     public SettingsEditor(Page parent) {
 *         super("Settings", parent);
 *     }
 *
 *     @Override
 *     protected int rows() {
 *         return 2;
 *     }
 *
 *     @Override
 *     protected void addFields(PlayerReference player, EditorFields fields) {
 *         var settings = Binding.config(CONFIG, Settings.class);
 *         var queue = settings.section("queue");
 *         fields.group("Queue", (page, group) -> {
 *             group.toggle("Announce Openings", queue.field("announceOpenings"));
 *             group.number("Check Interval", queue.field("checkIntervalTicks")).unit("tick", "ticks").steps(20, 40, 60).min(1);
 *         }).icon(Items.CLOCK);
 *         fields.item("Warp Button", settings.field("warpButtonItem"));
 *         fields.page("Difficulties", () -> new DifficultiesEditor(this));
 *     }
 * }
 * }</pre>
 */
public abstract class SettingsPage extends EditorPage {

    private volatile int page;

    /**
     * Creates a settings page.
     *
     * @param title the title of the page
     * @param parent the page that "Go Back" opens, or {@code null} to close
     */
    protected SettingsPage(Object title, @Nullable Page parent) {
        super(title, parent);
    }

    /**
     * Makes a settings page whose fields come from a function, for a group of settings that needs no class of its
     * own. For actions of the page, extend {@code SettingsPage} and override {@link #addControls}.
     *
     * <pre>{@code
     * fields.page("Queue", () -> SettingsPage.of("Queue", this, 2, (page, queueFields) -> {
     *     queueFields.number("Check Interval (ticks)", queue.field("checkIntervalTicks")).min(1);
     *     queueFields.toggle("Announce Openings", queue.field("announceOpenings"));
     * }));
     * }</pre>
     *
     * @param title the title of the page
     * @param parent the page that "Go Back" opens, or {@code null} to close
     * @param rows the number of rows, from 1 to 6. Each row holds settings.
     * @param fields adds the fields at each build. It gets the page, which is the parent of the pages that the fields
     *     open, and the fields.
     * @return the page
     * @throws IllegalArgumentException if the rows are not from 1 to 6
     */
    public static SettingsPage of(Object title, @Nullable Page parent, int rows, BiConsumer<? super SettingsPage, ? super EditorFields> fields) {
        if (rows < 1 || rows > 6) {
            throw new IllegalArgumentException("A settings page has 1 to 6 rows, not " + rows);
        }

        return new OfFunction(title, parent, rows, fields);
    }

    /**
     * Adds the settings, in the order that they show.
     *
     * @param player the player who views the page
     * @param fields receives the settings
     */
    protected abstract void addFields(PlayerReference player, EditorFields fields);

    /**
     * Adds the actions of the page, such as a delete button, in the action row below the chest:
     * {@code this.navigation().action(column)}, with a destructive action at column 8. The default adds none. The
     * settings fill the chest rows, so a button there covers a setting.
     *
     * <pre>{@code
     * @Override
     * protected void addControls(PlayerReference player, ButtonCollector buttons) {
     *     buttons.collect(ConfirmedButtons.confirmed(Button.builder().name(Tags.RED + "Delete Gym").item(Blocks.BARRIER).index(this.navigation().action(8)), click -> {
     *         Gyms.delete(this.gym);
     *         AtlantisUI.open(click.player(), this.parent());
     *     }));
     * }
     * }</pre>
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    protected void addControls(PlayerReference player, ButtonCollector buttons) {}

    /**
     * Gets the number of rows. Each row holds settings: the page buttons and "Go Back" are below the chest.
     *
     * @return the number of rows, from 1 to 6. The default is 6.
     */
    @Override
    protected int rows() {
        return 6;
    }

    /**
     * Gets the page that the settings show when they open: the page of the last setting that opened another page.
     *
     * @return the start page
     */
    @Override
    protected final int startPage() {
        return this.page;
    }

    /**
     * Adds the settings on pages, the page buttons and the controls.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    protected final void addPageButtons(PlayerReference player, ButtonCollector buttons) {
        var fields = new EditorFields(this, player);
        this.addFields(player, fields);

        var navigation = this.navigation();
        var controls = PageControls.of(buttons, collector -> this.addControls(player, collector));
        var pages = fields.collect(buttons, navigation.contentSlots());
        EditorButtons.pageButtons(buttons, pages, navigation);
        controls.release();
    }

    /**
     * Counts the settings that this page and each page of its groups show to a player. Tests use it through
     * {@code AddonTesting.fieldCounts} to keep each page at about a dozen settings.
     *
     * @param player the player who views the page
     * @return the number of settings, with the barriers of gated settings, for the plain title path of each page,
     *     such as {@code Gym Data} and {@code Gym Data > Battle}. A page that the player may not see has none.
     */
    @ApiStatus.Internal
    public final Map<String, Integer> fieldCounts(PlayerReference player) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        var title = TextUtils.plain(this.title());
        if (!this.isAllowed(player)) {
            counts.put(title, 0);
            return counts;
        }

        var fields = new EditorFields(this, player);
        this.addFields(player, fields);
        fields.count(title, counts);
        return counts;
    }

    /**
     * Keeps the page of group 0 that the settings show, so that they open on it again.
     *
     * @param page the page
     */
    @ApiStatus.Internal
    public final void keepPage(int page) {
        this.page = page;
    }

    /**
     * A settings page whose fields come from a function. See {@link #of}.
     */
    private static final class OfFunction extends SettingsPage {

        private final int rows;
        private final BiConsumer<? super SettingsPage, ? super EditorFields> fields;

        /**
         * Creates the page.
         *
         * @param title the title of the page
         * @param parent the page that "Go Back" opens, or {@code null} to close
         * @param rows the number of rows, from 2 to 6
         * @param fields adds the fields
         */
        private OfFunction(Object title, @Nullable Page parent, int rows, BiConsumer<? super SettingsPage, ? super EditorFields> fields) {
            super(title, parent);
            this.rows = rows;
            this.fields = fields;
        }

        @Override
        protected int rows() {
            return this.rows;
        }

        @Override
        protected void addFields(PlayerReference player, EditorFields fields) {
            this.fields.accept(this, fields);
        }
    }
}
