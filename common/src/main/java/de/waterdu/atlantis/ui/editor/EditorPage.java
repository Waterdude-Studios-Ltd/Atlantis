package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.trident.TineOwnership;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.ui.api.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.function.Consumer;

/**
 * The base of each page of the editor kit: a page with a title, a parent page and a "Go Back" button. The kit pages
 * ({@link NumberPage}, {@link SettingsPage} and the others) extend it. A Tine can extend it for a page of its own that
 * looks and acts the same.
 *
 * <ul>
 *     <li>"Go Back" opens the parent page, with any mouse button. Without a parent, it closes the page.</li>
 *     <li>A page shows a change with {@link #refresh(PlayerReference)}, which keeps the current pages of its lists.</li>
 *     <li>The page belongs to the Tine that makes it, or else to the Tine of its parent. A teardown of that Tine
 *     closes it.</li>
 * </ul>
 */
public abstract class EditorPage implements Page {

    private final Object title;
    private final @Nullable Page parent;
    private final @Nullable String owner;

    /**
     * Creates a page.
     *
     * @param title the title, as any value that {@code PageOptions.Builder#title} accepts
     * @param parent the page that "Go Back" opens, or {@code null} to close
     */
    protected EditorPage(Object title, @Nullable Page parent) {
        this.title = title;
        this.parent = parent;
        this.owner = EditorPage.ownerOf(parent);
    }

    /**
     * Gets the title of the page.
     *
     * @return the title
     */
    public Object title() {
        return this.title;
    }

    /**
     * Gets the page that "Go Back" opens.
     *
     * @return the parent page, or {@code null} if "Go Back" closes the page
     */
    public @Nullable Page parent() {
        return this.parent;
    }

    /**
     * Gets the ID of the Tine that owns the page: the Tine that made it, or else the owner of its parent. The page is
     * an Atlantis class, so {@code AtlantisUI} reads this ID to close the page at a teardown of the Tine.
     *
     * @return the ID of the Tine, or {@code null} if no Tine owns the page
     */
    @ApiStatus.Internal
    public @Nullable String ownerTineId() {
        return this.owner;
    }

    /**
     * Gets the number of rows of the page.
     *
     * @return the number of rows, from 1 to 6. The default is 3.
     */
    protected int rows() {
        return 3;
    }

    /**
     * Gets the index of the "Go Back" button.
     *
     * @return the index. The default is the middle of the last row.
     */
    protected int backIndex() {
        return this.rows() * 9 - 5;
    }

    /**
     * Gets the page of group 0 that the page shows when it opens.
     *
     * @return the start page. The default is 0.
     */
    protected int startPage() {
        return 0;
    }

    /**
     * Gets the options of the page: the title, the rows, the start page and a hidden player inventory.
     *
     * @param player the player who views the page
     * @return the page options
     */
    @Override
    public final PageOptions options(PlayerReference player) {
        return PageOptions.builder()
                .title(this.title)
                .rows(this.rows())
                .startPage(this.startPage())
                .inventoryHidden(true)
                .build();
    }

    /**
     * Adds the buttons of the page, then the "Go Back" button.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    public final void addButtons(PlayerReference player, ButtonCollector buttons) {
        this.addPageButtons(player, buttons);
        buttons.collect(EditorButtons.back(this.parent, this.backIndex()));
    }

    /**
     * Adds the buttons of the page, without the "Go Back" button.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    protected abstract void addPageButtons(PlayerReference player, ButtonCollector buttons);

    /**
     * Opens the parent page, or closes the page if it has no parent.
     *
     * @param player the player
     */
    public final void back(PlayerReference player) {
        AtlantisUI.open(player, this.parent);
    }

    /**
     * Shows the page again with new contents. The pages of its lists do not change.
     *
     * @param player the player
     */
    public final void refresh(PlayerReference player) {
        AtlantisUI.update(player, this);
    }

    /**
     * Closes the page, asks the player in chat, and opens the page again after the answer. If the player cancels or
     * the time runs out, the page opens again without a change. If another page opens, another prompt asks, or the
     * player logs out, the page does not open again. The prompt belongs to the Tine that owns the page.
     *
     * @param player the player
     * @param prompt the prompt
     * @param onAnswer gets the valid answer, on the server thread, before the page opens again
     */
    protected final void ask(PlayerReference player, ChatPrompt prompt, Consumer<String> onAnswer) {
        var entity = player.entityDirect();
        if (entity == null) {
            return;
        }

        AtlantisUI.close(entity);
        Runnable ask = () -> prompt.ask(entity, answer -> {
            onAnswer.accept(answer);
            AtlantisUI.open(entity, this);
        }, reason -> {
            if (reason == ChatPrompt.EndReason.CANCELLED || reason == ChatPrompt.EndReason.TIMED_OUT) {
                AtlantisUI.open(entity, this);
            }
        });
        if (this.owner == null) {
            ask.run();
        } else {
            TineOwnership.runAs(this.owner, ask);
        }
    }

    /**
     * Finds the owner of a new page: the calling Tine, or else the owner of the parent page.
     *
     * @param parent the parent page, or {@code null}
     * @return the ID of the owning Tine, or {@code null}
     */
    private static @Nullable String ownerOf(@Nullable Page parent) {
        var caller = TineOwnership.callerTine().orElse(null);
        if (caller != null) {
            return caller;
        }

        if (parent instanceof EditorPage editor && editor.ownerTineId() != null) {
            return editor.ownerTineId();
        }

        return parent == null ? null : TineOwnership.ownerOfObject(parent).orElse(null);
    }
}
