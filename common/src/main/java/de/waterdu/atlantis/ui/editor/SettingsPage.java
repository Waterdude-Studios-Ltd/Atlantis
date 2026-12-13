package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.util.entity.PlayerReference;
import org.jspecify.annotations.Nullable;

/**
 * A page with one button for each setting. A Tine adds each setting in one line in {@link #addFields}, and the page
 * lays the buttons out in order, on more pages if needed. A click on a setting opens the kit page that edits it, and
 * "Go Back" on that page returns to the same page of the settings.
 *
 * <p>Slots, with the default of 6 rows: 0 to 44 the settings, 45 previous page, 49 "Go Back", 53 next page. Put more
 * buttons in the free slots of the last row with {@link #addControls}.
 *
 * <pre>{@code
 * public final class SettingsEditor extends SettingsPage {
 *
 *     public SettingsEditor(Page parent) {
 *         super("Settings", parent);
 *     }
 *
 *     @Override
 *     protected void addFields(PlayerReference player, EditorFields fields) {
 *         var settings = Binding.config(CONFIG, Settings.class);
 *         var queue = settings.section("queue");
 *         fields.toggle("Announce Openings", settings.field("announceOpenings"));
 *         fields.number("Queue Check Interval (ticks)", queue.field("checkIntervalTicks")).steps(20, 40, 60).min(1);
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
     * Adds the settings, in the order that they show.
     *
     * @param player the player who views the page
     * @param fields receives the settings
     */
    protected abstract void addFields(PlayerReference player, EditorFields fields);

    /**
     * Adds more buttons, such as a delete button, in the free slots of the last row: with 6 rows, 46 to 48 and 50 to
     * 52. The default adds none.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    protected void addControls(PlayerReference player, ButtonCollector buttons) {}

    /**
     * Gets the number of rows.
     *
     * @return the number of rows, from 2 to 6. The default is 6.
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

        var rows = this.rows();
        var pages = fields.collect(buttons, (rows - 1) * 9);
        EditorButtons.pageButtons(buttons, pages, rows * 9 - 9, rows * 9 - 1);
        this.addControls(player, buttons);
    }

    /**
     * Keeps the page of group 0 that the settings show, so that they open on it again.
     *
     * @param page the page
     */
    final void keepPage(int page) {
        this.page = page;
    }
}
