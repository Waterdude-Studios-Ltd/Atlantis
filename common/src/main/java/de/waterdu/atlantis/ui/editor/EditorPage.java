package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Navigation;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.ui.editor.page.ListPage;
import de.waterdu.atlantis.ui.editor.page.NumberPage;
import de.waterdu.atlantis.ui.editor.page.SettingsPage;
import de.waterdu.atlantis.ui.internal.AtlantisContainerMenuInternal;
import de.waterdu.atlantis.util.concurrency.Concurrency;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.Tags;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The base of each page of the editor kit: a page with a title, a parent page and a "Go Back" button. The kit pages
 * ({@link NumberPage}, {@link SettingsPage} and the others) extend it. An addon can extend it for a page of its own
 * that looks and acts the same.
 *
 * <ul>
 *     <li>The title of the menu is the path to the page, such as {@code Gyms > Fire > Battle}
 *     ({@link #menuTitle()}).</li>
 *     <li>"Go Back" opens the parent page, with any mouse button. Without a parent, it closes the page. It is in the
 *     middle of the navigation bar, below the chest, and the chest rows hold only the content of the page
 *     ({@link #navigation()}).</li>
 *     <li>A page shows a change with {@link #refresh(PlayerReference)}, which keeps the current pages of its lists.</li>
 *     <li>The page belongs to the addon that makes it, or else to the addon of its parent. A teardown of that addon
 *     closes it.</li>
 *     <li>A click outside the screen keeps the page in {@link EditorHistory} and closes it.</li>
 *     <li>{@link #requires} adds a permission gate, which the page and its child pages check at each build and again
 *     at each change: each click on a button of the page ({@link #acceptsClick}), each answer to a chat prompt of the
 *     page ({@link #ask}), and each change that the page makes later ({@link #allowsChange}). A refused change changes
 *     nothing: the player gets one message, and the page goes back to the first page above it that the player may
 *     still see, or closes.</li>
 * </ul>
 *
 * <p>Gate the first page of an editor in its constructor. Each page below it gives that page, or a page under it, as
 * its parent, so the gate covers the whole editor:
 *
 * <pre>{@code
 * public StartUI() {
 *     super("AquaGyms", null);
 *     this.requires("aquagyms.admin.editor", PermissionDefault.GAMEMASTER);
 * }
 * }</pre>
 *
 * A page without a gate is open to every player who can open it. Use that only for a page that is meant to be open to
 * all.
 */
public abstract class EditorPage implements Page {

    private final Object title;
    private final @Nullable Page parent;
    private final @Nullable String owner;
    private final List<Gate> gates = new CopyOnWriteArrayList<>();
    private final Map<Button, List<Gate>> buttonGates = Collections.synchronizedMap(new WeakHashMap<>());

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
     * Gets the title that the menu shows. The default is the path to the page: the titles of its editor parent pages
     * in dark gray, then its own title, such as {@code Gyms > Fire > Battle}. A path that is too wide for the menu
     * loses parents from its start, and {@code …} shows that they are missing. A page without an editor page as its
     * parent shows its title. Override it to show a title of your own.
     *
     * @return the title, as any value that {@code PageOptions.Builder#title} accepts
     */
    protected Object menuTitle() {
        return TitlePath.of(this);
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
     * Gets the ID of the addon that owns the page: the addon that made it, or else the owner of its parent. The page is
     * an Atlantis class, so {@code AtlantisUI} reads this ID to close the page at a teardown of the addon.
     *
     * @return the ID of the addon, or {@code null} if no addon owns the page
     */
    @ApiStatus.Internal
    public @Nullable String ownerAddonId() {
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
     * Checks if the page shows the player inventory. Override it only for a page where the player must see or use the
     * items of their inventory. Its navigation bar is then its last chest row (see {@link Navigation}).
     *
     * @return {@code true} to show the player inventory. The default is {@code false}: the inventory section holds the
     *     navigation bar and the action row.
     */
    protected boolean showsInventory() {
        return false;
    }

    /**
     * Gets the standard places of the navigation of the page: "Go Back" and the page buttons on the navigation bar,
     * and the actions of the page in the action row, both in the inventory section below the chest.
     *
     * @return the places for the rows of the page
     */
    public final Navigation navigation() {
        var rows = Math.clamp(this.rows(), 1, 6);
        return this.showsInventory() ? Navigation.withInventory(rows) : Navigation.of(rows);
    }

    /**
     * Gets the index of the "Go Back" button.
     *
     * @return the index. The default is the middle of the navigation bar, below the chest.
     */
    protected int backIndex() {
        return this.navigation().back();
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
     * Gets the options of the page: the title of {@link #menuTitle()}, the rows, the start page and a hidden player
     * inventory, whose section holds the navigation. With {@link #showsInventory()}, the inventory shows.
     *
     * @param player the player who views the page
     * @return the page options
     */
    @Override
    public final PageOptions options(PlayerReference player) {
        return PageOptions.builder()
                .title(this.menuTitle())
                .rows(this.rows())
                .startPage(this.startPage())
                .inventoryHidden(!this.showsInventory())
                .outsideScreenClick(click -> Concurrency.sync(() -> this.keep(click.player())))
                .build();
    }

    /**
     * Adds the buttons of the page, then the "Go Back" button. A player who fails a permission gate of the page or of
     * a parent page sees only a "No Permission" barrier and "Go Back".
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    public final void addButtons(PlayerReference player, ButtonCollector buttons) {
        if (this.isAllowed(player)) {
            this.addPageButtons(player, buttons);
        } else {
            buttons.collect(EditorButtons.noPermission(this.backIndex() == 4 ? 3 : 4));
        }

        buttons.collect(EditorButtons.back(this.parent, this.backIndex()));
    }

    /**
     * Adds a permission gate. The page checks it each time it builds, so a page that opens again, for example from
     * {@link EditorHistory}, checks it again, and again at each change (see {@link EditorPage}). The pages that have
     * this page as their parent check it too. Give the node as a constant, so that the permission manifest of the addon
     * lists it.
     *
     * @param node the permission node
     * @param fallback the default of the node
     * @return this page
     */
    public final EditorPage requires(String node, PermissionDefault fallback) {
        this.gates.add(new Gate(node, fallback));
        return this;
    }

    /**
     * Checks the permission gates of the page and of its parent pages.
     *
     * @param player the player
     * @return {@code true} if the player passes every gate
     */
    public final boolean isAllowed(PlayerReference player) {
        return Gate.passes(player, this.gates) && (!(this.parent instanceof EditorPage editor) || editor.isAllowed(player));
    }

    /**
     * Checks the gates of the page again before a click reaches the page and its button. A click on a button of a
     * field with gates of its own ({@link EditorFields.Field#requires}) checks those gates too. On a refusal, nothing
     * changes and the player gets one message: without a gate of the page, the page goes back to the first page above
     * it that the player may still see, or closes; without a gate of the field, the page shows again, with a barrier in
     * the field. A click on a navigation button, such as "Go Back", gives no message. A click outside the screen always
     * goes through, because it only keeps the page.
     *
     * @param player the player who clicked
     * @param button the clicked button
     * @return {@code true} if the player passes every gate
     */
    @Override
    public final boolean acceptsClick(PlayerReference player, Button button) {
        if (button.index() == AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX) {
            return true;
        }

        if (!this.isAllowed(player)) {
            this.refuse(player, !button.isNavigation());
            return false;
        }

        var gates = this.buttonGates.get(button);
        if (gates != null && !Gate.passes(player, gates)) {
            player.send(Strings.Editor.NoPermissionToChange.warning());
            this.refresh(player);
            return false;
        }

        return true;
    }

    /**
     * Checks the gates of the page again before a change that does not come from a click on the page, such as the
     * answer to a chat prompt or the last step of an add that takes more than one step. The kit calls it for its own
     * changes. Call it in code of the addon that changes something later on behalf of the player. On a refusal, the
     * player gets one message and the page goes back to the first page above it that the player may still see, or
     * closes.
     *
     * <pre>{@code
     * Profiles.lookUp(name).thenAccept(uuid -> Concurrency.sync(() -> {
     *     if (page.allowsChange(player)) {
     *         data.addLeader(uuid);
     *         page.refresh(player);
     *     }
     * }));
     * }</pre>
     *
     * @param player the player who makes the change
     * @return {@code true} if the player passes every gate, so that the change may go on
     */
    public final boolean allowsChange(PlayerReference player) {
        if (this.isAllowed(player)) {
            return true;
        }

        this.refuse(player, true);
        return false;
    }

    /**
     * Gives a button of the page gates of its own, which {@link #acceptsClick} checks at each click.
     *
     * @param button the button
     * @param gates the permission nodes and their defaults
     */
    @ApiStatus.Internal
    public final void gate(Button button, List<Map.Entry<String, PermissionDefault>> gates) {
        if (!gates.isEmpty()) {
            this.buttonGates.put(button, gates.stream().map(gate -> new Gate(gate.getKey(), gate.getValue())).toList());
        }
    }

    /**
     * Refuses a change: tells the player, then opens the first page above this page that the player may still see, or
     * closes the page if there is none.
     *
     * @param player the player
     * @param tell {@code true} to send the message
     */
    private void refuse(PlayerReference player, boolean tell) {
        if (tell) {
            player.send(Strings.Editor.NoPermissionToChange.warning());
        }

        AtlantisUI.open(player, EditorPage.firstAllowed(this.parent, player));
    }

    /**
     * Finds the first page, from a page up through its parents, that a player may see: the page itself if it is not
     * an editor page or the player passes its gates, else the first parent that is.
     *
     * @param page the page to start at, or {@code null}
     * @param player the player
     * @return the page, or {@code null} if the player may see none of them
     */
    static @Nullable Page firstAllowed(@Nullable Page page, PlayerReference player) {
        var target = page;
        while (target instanceof EditorPage editor && !editor.isAllowed(player)) {
            target = editor.parent();
        }

        return target;
    }

    /**
     * Gets the message that a player gets when a click outside the screen keeps the page in {@link EditorHistory}.
     * Override it in the first page of the editor to name the command that opens the editor.
     *
     * @return the message. The default is the message of the parent page, if it is an editor page.
     */
    protected Object keptMessage() {
        if (this.parent instanceof EditorPage editor) {
            return editor.keptMessage();
        }

        return Tags.GRAY + "The editor page is kept. Open the editor again to return to it.";
    }

    /**
     * Keeps the page in {@link EditorHistory}, closes it and tells the player. Runs on the server thread.
     *
     * @param player the player
     */
    private void keep(PlayerReference player) {
        var entity = player.entity();
        if (entity == null) {
            return;
        }

        EditorHistory.remember(player, this);
        AtlantisUI.close(entity);
        player.send(this.keptMessage());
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
     * Closes the page, asks the player in chat, and opens the page again after the answer. The answer is used only if
     * the player still passes the gates of the page ({@link #allowsChange}). If the player cancels or the time runs
     * out, the page opens again without a change. If another page opens, another prompt asks, the player
     * logs out, or a config of the addon is read again, the page does not open again. The prompt belongs to the addon
     * that owns the page. Code outside the page can call it too, for example the "Add" action of a {@link ListPage}.
     *
     * @param player the player
     * @param prompt the prompt
     * @param onAnswer gets the valid answer, on the server thread, before the page opens again
     */
    public final void ask(PlayerReference player, ChatPrompt prompt, Consumer<String> onAnswer) {
        this.ask(player, prompt, onAnswer, true);
    }

    /**
     * Closes the page and asks the player in chat, as {@link #ask} does, but does not open the page again after the
     * answer: the handler opens the next page, for example a new entry, or this page after work that ends later. If
     * the player cancels or the time runs out, the page opens again.
     *
     * <pre>{@code
     * list.onAdd(player -> list.askThen(player, NAME, name -> AtlantisUI.open(player, new CategoryEditor(Categories.add(name), list))));
     * }</pre>
     *
     * @param player the player
     * @param prompt the prompt
     * @param onAnswer gets the valid answer on the server thread, and opens the next page
     */
    public final void askThen(PlayerReference player, ChatPrompt prompt, Consumer<String> onAnswer) {
        this.ask(player, prompt, onAnswer, false);
    }

    /**
     * Closes the page and asks the player in chat, as the addon that owns the page.
     *
     * @param player the player
     * @param prompt the prompt
     * @param onAnswer gets the valid answer
     * @param reopen {@code true} to open the page again after the answer
     */
    private void ask(PlayerReference player, ChatPrompt prompt, Consumer<String> onAnswer, boolean reopen) {
        var entity = player.entity();
        if (entity == null) {
            return;
        }

        AtlantisUI.close(entity);
        var reloading = prompt.toBuilder().endsOnReload().build();
        Runnable ask = () -> reloading.ask(entity, answer -> {
            if (!this.allowsChange(player)) {
                return;
            }

            onAnswer.accept(answer);
            if (reopen) {
                AtlantisUI.open(player, this);
            }
        }, reason -> {
            if (reason == ChatPrompt.EndReason.CANCELLED || reason == ChatPrompt.EndReason.TIMED_OUT) {
                AtlantisUI.open(player, this);
            }
        });
        if (this.owner == null) {
            ask.run();
        } else {
            AddonOwnership.runAs(this.owner, ask);
        }
    }

    /**
     * Finds the owner of a new page: the calling addon, or else the owner of the parent page.
     *
     * @param parent the parent page, or {@code null}
     * @return the ID of the owning addon, or {@code null}
     */
    private static @Nullable String ownerOf(@Nullable Page parent) {
        var caller = AddonOwnership.callerAddon();
        if (caller != null) {
            return caller;
        }

        if (parent instanceof EditorPage editor && editor.ownerAddonId() != null) {
            return editor.ownerAddonId();
        }

        return parent == null ? null : AddonOwnership.ownerOfObject(parent);
    }

    /**
     * A permission gate of a page or of a button.
     *
     * @param node the permission node
     * @param fallback the default of the node
     */
    private record Gate(String node, PermissionDefault fallback) {

        /**
         * Checks the gates for a player.
         *
         * @param player the player
         * @param gates the gates
         * @return {@code true} if the player passes every gate
         */
        static boolean passes(PlayerReference player, List<Gate> gates) {
            for (var gate : gates) {
                if (!player.permission(gate.node(), gate.fallback())) {
                    return false;
                }
            }

            return true;
        }
    }
}
