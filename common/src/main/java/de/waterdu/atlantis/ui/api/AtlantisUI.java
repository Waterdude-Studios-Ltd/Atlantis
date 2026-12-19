package de.waterdu.atlantis.ui.api;

import com.google.common.collect.Lists;
import com.google.common.collect.Sets;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.meta.PageEventPayload;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.ui.editor.EditorHistory;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.ui.internal.AtlantisContainerMenuInternal;
import de.waterdu.atlantis.ui.internal.AtlantisInventoryInternal;
import de.waterdu.atlantis.ui.internal.Buttons;
import de.waterdu.atlantis.ui.internal.CloseReason;
import de.waterdu.atlantis.ui.internal.CreativeSlotGuard;
import de.waterdu.atlantis.ui.internal.InventoryListener;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.concurrency.Concurrency;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.Text;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.network.protocol.game.ClientboundContainerSetDataPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.VisibleForTesting;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * <h1>AtlantisUI</h1>
 * Chest UIs made in Forge directly.
 *
 * @author Sam Plummer sam@waterdu.de
 * @version 1.0
 * @since 02/03/2019
 */
public final class AtlantisUI {

    /**
     * Pages that open when the player has no other screen open. The server tick opens and removes them. A page goes in
     * with {@link #open(Player, Page, boolean)}, and {@link #dropWaiting(Player, Predicate)} takes it out together with
     * the buttons that wait with it.
     */
    private static final Map<UUID, Page> FUTURE_OPEN = new ConcurrentHashMap<>();
    /**
     * Players whose button presses have no effect. A button press adds the player.
     * The next display update or page open removes the player.
     */
    public static final Set<UUID> LOCKED = Sets.newConcurrentHashSet();
    private static final Map<UUID, Waiting> WAITING = new ConcurrentHashMap<>();
    private static final Map<UUID, AtomicLong> OPEN_SEQUENCE = new ConcurrentHashMap<>();
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);

    private AtlantisUI() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Closes every open page of the addon at once, and drops the pages of the addon that wait to open. A page belongs
     * to the addon if the addon owns the page class, or a click handler, click guard or update task of one of its
     * buttons. An editor kit page belongs to the addon in {@link EditorPage#ownerAddonId()}. Call it on the server
     * thread, before the teardown of the addon.
     *
     * @param addonId the ID of the addon
     * @return the number of closed and dropped pages
     */
    public static int closeOwnedBy(String addonId) {
        var count = 0;
        for (var uuid : List.copyOf(AtlantisUI.FUTURE_OPEN.keySet())) {
            if (AtlantisUI.dropWaiting(uuid, page -> AtlantisUI.isOwnedBy(addonId, page, null))) {
                count++;
            }
        }

        var server = Mods.modLoader().server();
        if (server == null) {
            return count;
        }

        for (var player : server.getPlayerList().getPlayers()) {
            var container = AtlantisUI.currentContainer(player);
            if (container == null) {
                continue;
            }

            var inventory = container.atlantisInventory();
            if (AtlantisUI.isOwnedBy(addonId, inventory.page(), inventory.buttons())) {
                container.setCloseReason(CloseReason.FORCED);
                player.closeContainer();
                AtlantisUI.LOCKED.remove(player.getUUID());
                count++;
            }
        }

        return count;
    }

    /**
     * Counts the open pages of the addon and the pages of the addon that wait to open.
     *
     * @param addonId the ID of the addon
     * @return the number of pages of the addon
     */
    public static int countOwnedBy(String addonId) {
        var count = 0;
        for (var page : AtlantisUI.FUTURE_OPEN.values()) {
            if (AtlantisUI.isOwnedBy(addonId, page, null)) {
                count++;
            }
        }

        var server = Mods.modLoader().server();
        if (server != null) {
            for (var player : server.getPlayerList().getPlayers()) {
                var container = AtlantisUI.currentContainer(player);
                if (container != null && AtlantisUI.isOwnedBy(addonId, container.atlantisInventory().page(), container.atlantisInventory().buttons())) {
                    count++;
                }
            }
        }

        return count;
    }

    /**
     * Gets the page of the open Atlantis menu of the player.
     *
     * @param player the player
     * @return the page, or {@code null} if the player is offline or has no Atlantis menu open
     */
    public static @Nullable Page openPage(PlayerReference player) {
        var container = AtlantisUI.currentContainer(player);
        return container == null ? null : container.atlantisInventory().page();
    }

    /**
     * Gets the page of the open Atlantis menu of the player.
     *
     * @param player the player
     * @return the page, or {@code null} if the player has no Atlantis menu open
     */
    public static @Nullable Page openPage(Player player) {
        var container = AtlantisUI.currentContainer(player);
        return container == null ? null : container.atlantisInventory().page();
    }

    /**
     * Gets the page that waits to open for the player, from {@link #open(Player, Page, boolean)} or a page that refused
     * to close. It opens when the player has no other screen open.
     *
     * @param player the player
     * @return the page, or {@code null} if no page waits
     */
    public static @Nullable Page waitingPage(PlayerReference player) {
        return AtlantisUI.waitingPage(player.uuid());
    }

    /**
     * Gets the page that waits to open for the player. See {@link #waitingPage(PlayerReference)}.
     *
     * @param player the player
     * @return the page, or {@code null} if no page waits
     */
    public static @Nullable Page waitingPage(Player player) {
        return AtlantisUI.waitingPage(player.getUUID());
    }

    /**
     * Gets the page that waits to open for the player.
     *
     * @param uuid the UUID of the player
     * @return the page, or {@code null} if no page waits
     */
    private static @Nullable Page waitingPage(UUID uuid) {
        return AtlantisUI.FUTURE_OPEN.get(uuid);
    }

    /**
     * Checks if a page of a kind is open for the player or waits to open, for example before an addon offers the page a
     * second time.
     *
     * <pre>{@code
     * if (!AtlantisUI.isOpenOrWaiting(player, TeamSelectionUI.class::isInstance)) {
     *     AtlantisUI.open(player, new TeamSelectionUI(challenge), true);
     * }
     * }</pre>
     *
     * @param player the player
     * @param filter accepts the pages of the kind
     * @return {@code true} if the filter accepts the open page or the page that waits
     */
    public static boolean isOpenOrWaiting(PlayerReference player, Predicate<? super Page> filter) {
        return AtlantisUI.matches(AtlantisUI.openPage(player), filter) || AtlantisUI.matches(AtlantisUI.waitingPage(player), filter);
    }

    /**
     * Checks if a page of a kind is open for the player or waits to open. See
     * {@link #isOpenOrWaiting(PlayerReference, Predicate)}.
     *
     * @param player the player
     * @param filter accepts the pages of the kind
     * @return {@code true} if the filter accepts the open page or the page that waits
     */
    public static boolean isOpenOrWaiting(Player player, Predicate<? super Page> filter) {
        return AtlantisUI.matches(AtlantisUI.openPage(player), filter) || AtlantisUI.matches(AtlantisUI.waitingPage(player), filter);
    }

    /**
     * Removes the page that waits to open for the player if the filter accepts it, with the buttons that wait with it.
     * The open page and a page of another kind that waits stay. Call it on the server thread, so that the page cannot
     * open in the same tick.
     *
     * <pre>{@code
     * if (AtlantisUI.openPage(player) instanceof TeamSelectionUI) {
     *     AtlantisUI.close(player);
     * } else {
     *     AtlantisUI.dropWaiting(player, TeamSelectionUI.class::isInstance);
     * }
     * }</pre>
     *
     * @param player the player
     * @param filter accepts the page to remove
     * @return {@code true} if a page was removed
     */
    public static boolean dropWaiting(PlayerReference player, Predicate<? super Page> filter) {
        return AtlantisUI.dropWaiting(player.uuid(), filter);
    }

    /**
     * Removes the page that waits to open for the player if the filter accepts it. See
     * {@link #dropWaiting(PlayerReference, Predicate)}.
     *
     * @param player the player
     * @param filter accepts the page to remove
     * @return {@code true} if a page was removed
     */
    public static boolean dropWaiting(Player player, Predicate<? super Page> filter) {
        return AtlantisUI.dropWaiting(player.getUUID(), filter);
    }

    /**
     * Removes the page that waits to open for the player if the filter accepts it, and the buttons or the inventory
     * that wait with that page.
     *
     * @param uuid the UUID of the player
     * @param filter accepts the page to remove
     * @return {@code true} if a page was removed
     */
    private static boolean dropWaiting(UUID uuid, Predicate<? super Page> filter) {
        var page = AtlantisUI.waitingPage(uuid);
        if (page == null || !filter.test(page) || !AtlantisUI.FUTURE_OPEN.remove(uuid, page)) {
            return false;
        }

        AtlantisUI.WAITING.computeIfPresent(uuid, (key, waiting) -> waiting.page() == page ? null : waiting);
        return true;
    }

    /**
     * Makes a page wait to open for a player in a unit test, for {@code de.waterdu.atlantis.testing.AddonTesting}. A
     * unit test has no {@link ServerPlayer}, so {@link #open(Player, Page, boolean)} cannot make a page wait there. The
     * page never opens, because no server tick runs.
     *
     * @param player the player, such as a test player
     * @param page the page that waits
     * @throws IllegalStateException if a server runs
     */
    @ApiStatus.Internal
    @VisibleForTesting
    public static void waitForTesting(PlayerReference player, Page page) {
        if (Mods.isDelegatePresent(ModLoaderDelegate.class) && Mods.modLoader().server() != null) {
            throw new IllegalStateException("A page waits for a test player only in unit tests without a server");
        }

        AtlantisUI.FUTURE_OPEN.put(player.uuid(), page);
        AtlantisUI.WAITING.remove(player.uuid());
    }

    /**
     * Checks a page with a filter.
     *
     * @param page the page, or {@code null}
     * @param filter the filter
     * @return {@code true} if the page is not {@code null} and the filter accepts it
     */
    private static boolean matches(@Nullable Page page, Predicate<? super Page> filter) {
        return page != null && filter.test(page);
    }

    /**
     * Checks if the page or its buttons belong to the addon.
     *
     * @param addonId the ID of the addon
     * @param page the page
     * @param buttons the buttons of the page, or {@code null} to check only the page
     * @return {@code true} if the addon owns the page class, an editor kit page, or a handler, guard or update task of
     *     a button
     */
    private static boolean isOwnedBy(String addonId, Page page, @Nullable Buttons buttons) {
        if (AtlantisUI.isOwned(addonId, page) || page instanceof EditorPage editor && addonId.equals(editor.ownerAddonId())) {
            return true;
        }

        if (buttons == null) {
            return false;
        }

        var owned = new AtomicBoolean(false);
        buttons.forEachButton(0, (counter, button, group, pageId) -> {
            if (button != null && !owned.get()) {
                for (var task : button.onClickTasks()) {
                    if (AtlantisUI.isOwned(addonId, task.handler()) || AtlantisUI.isOwned(addonId, task.guard())) {
                        owned.set(true);
                    }
                }

                for (var task : button.updateTasks()) {
                    if (AtlantisUI.isOwned(addonId, task) || AtlantisUI.isOwned(addonId, task.task())) {
                        owned.set(true);
                    }
                }
            }
            return counter + 1;
        });

        return owned.get();
    }

    /**
     * @param addonId the ID of the addon
     * @param object the object, or {@code null}
     * @return {@code true} if the addon owns the class of the object
     */
    private static boolean isOwned(String addonId, @Nullable Object object) {
        return object != null && addonId.equals(AddonOwnership.ownerOfObject(object));
    }

    /**
     * Registers the server tick listener that updates and opens pages. Only the first call has an effect.
     */
    public static void register() {
        if (!AtlantisUI.REGISTERED.getAndSet(true)) {
            InventoryListener.register();
            ChatPrompt.register();
            EditorHistory.register();
            Mods.modLoader().event(UEvent.LOG_OUT).listen(payload -> {
                if (payload.player() instanceof ServerPlayer player) {
                    AtlantisUI.forget(player);
                }
                return InteractionResult.PASS;
            });
        }
    }

    /**
     * Forgets the UI state of a player that logs out: waiting pages, the lock, the open sequence and the creative slot
     * guard. The open menu closes as {@link CloseReason#FORCED}, so it cannot ask to open again.
     *
     * @param player the player that logs out
     */
    private static void forget(ServerPlayer player) {
        var uuid = player.getUUID();
        AtlantisUI.FUTURE_OPEN.remove(uuid);
        AtlantisUI.WAITING.remove(uuid);
        AtlantisUI.LOCKED.remove(uuid);
        AtlantisUI.OPEN_SEQUENCE.remove(uuid);
        CreativeSlotGuard.forget(uuid);

        if (player.containerMenu instanceof AtlantisContainerMenuInternal menu) {
            menu.setCloseReason(CloseReason.FORCED);
        }
    }

    /**
     * Opens a UI page. All UI pages must be instances of a class implementing {@link Page}.
     *
     * @param player the user to display the page to
     * @param page the page to display. null closes any currently open page.
     * @return whether this action was successful
     */
    public static boolean open(PlayerReference player, @Nullable Page page) {
        return AtlantisUI.open(player, page, null);
    }

    /**
     * Opens a UI page. All UI pages must be instances of a class implementing {@link Page}.
     *
     * @param player the user to display the page to
     * @param page the page to display. null closes any currently open page.
     * @return whether this action was successful
     */
    public static boolean open(Player player, @Nullable Page page) {
        return AtlantisUI.open(player, page, null);
    }

    /**
     * Updates a UI page. Keeps the page and group positions and updates the button contents. It opens the page also
     * if the player closed it or opened another page in the meantime, so use {@link #refresh(PlayerReference, Page)}
     * in update tasks and in work that ends later.
     *
     * @param player the user to display the page to
     * @param page the page to display. null closes any currently open page.
     * @return whether this action was successful
     */
    public static boolean update(PlayerReference player, @Nullable Page page) {
        return AtlantisUI.open(player.entity(), page, null, false, true);
    }

    /**
     * Updates a UI page. Keeps the page and group positions and updates the button contents.
     *
     * @param player the user to display the page to
     * @param page the page to display. null closes any currently open page.
     * @return whether this action was successful
     */
    public static boolean update(Player player, @Nullable Page page) {
        return AtlantisUI.open(player, page, null, false, true);
    }

    /**
     * Shows the page again with new contents, but only while the player looks at it. Use it in update tasks and in
     * other work that ends later, where the player can close the page or open another one in the meantime. It keeps the
     * page and group positions, as {@link #update(Player, Page)} does, but it never opens a page: it does nothing if
     * the open menu of the player does not show the page now, or no longer shows it when the new contents are ready.
     * It also does nothing if an open or a close for the player comes before the new contents are ready.
     *
     * <pre>{@code
     * button.updateTask(20, (updated, tick, task) -> {
     *     if (!State.of(player.uuid()).equals(this.shown)) {
     *         AtlantisUI.refresh(player, this);
     *     }
     * });
     * }</pre>
     *
     * @param player the player
     * @param page the page to show again
     * @return {@code true} if the open menu of the player shows the page now, so that the new contents are built
     */
    public static boolean refresh(PlayerReference player, Page page) {
        return AtlantisUI.refresh(player.entity(), page);
    }

    /**
     * Shows the page again with new contents, but only while the player looks at it. See
     * {@link #refresh(PlayerReference, Page)}.
     *
     * @param player the player, or {@code null} for a player who is offline
     * @param page the page to show again
     * @return {@code true} if the open menu of the player shows the page now, so that the new contents are built
     */
    public static boolean refresh(@Nullable Player player, Page page) {
        if (!(player instanceof ServerPlayer serverPlayer) || !AtlantisUI.shows(serverPlayer, page)) {
            return false;
        }

        var sequence = AtlantisUI.currentSequence(serverPlayer.getUUID());
        var reference = PlayerReference.get(serverPlayer);
        Atlantis.THREAD_POOL.submit(() -> {
            var inventory = AtlantisUI.build(reference, serverPlayer, page, null);
            if (inventory == null) {
                return;
            }

            inventory.prepareDisplays();
            Concurrency.sync(() -> {
                if (AtlantisUI.shows(serverPlayer, page)) {
                    AtlantisUI.install(serverPlayer, inventory, sequence, true);
                }
            });
        });

        return true;
    }

    /**
     * Checks if the open menu of the player shows the page.
     *
     * @param player the player
     * @param page the page
     * @return {@code true} if the open menu is an Atlantis menu of the page
     */
    private static boolean shows(ServerPlayer player, Page page) {
        return player.containerMenu instanceof AtlantisContainerMenuInternal menu && menu.atlantisInventory().page() == page;
    }

    /**
     * Opens a UI page. All UI pages must be instances of a class implementing {@link Page}.
     * You can supply a {@link Buttons} object to override the contents of this page.
     *
     * @param player the user to display the page to
     * @param page the page to display. null closes any currently open page.
     * @param buttons a {@link Buttons} object to apply to this page
     * @return whether this action was successful
     */
    public static boolean open(PlayerReference player, @Nullable Page page, @Nullable Buttons buttons) {
        return AtlantisUI.open(player, page, buttons, false);
    }

    /**
     * Opens a UI page. All UI pages must be instances of a class implementing {@link Page}.
     * You can supply a {@link Buttons} object to override the contents of this page.
     *
     * @param player the user to display the page to
     * @param page the page to display. null closes any currently open page.
     * @param buttons a {@link Buttons} object to apply to this page
     * @return whether this action was successful
     */
    public static boolean open(Player player, @Nullable Page page, @Nullable Buttons buttons) {
        return AtlantisUI.open(player, page, buttons, false, false);
    }

    /**
     * Opens a UI page. All UI pages must be instances of a class implementing {@link Page}.
     * The page can wait until the player closes their current page. Then it opens.
     *
     * @param player the user to display the page to
     * @param page the page to display. null closes any currently open page.
     * @param waitForScreen whether to wait until the player closes their current page
     * @return whether this action was successful
     */
    public static boolean open(PlayerReference player, @Nullable Page page, boolean waitForScreen) {
        return AtlantisUI.open(player, page, null, waitForScreen);
    }

    /**
     * Opens a UI page. All UI pages must be instances of a class implementing {@link Page}.
     * The page can wait until the player closes their current page. Then it opens.
     *
     * @param player the user to display the page to
     * @param page the page to display. null closes any currently open page.
     * @param waitForScreen whether to wait until the player closes their current page
     * @return whether this action was successful
     */
    public static boolean open(Player player, @Nullable Page page, boolean waitForScreen) {
        return AtlantisUI.open(player, page, null, waitForScreen, false);
    }

    /**
     * Opens a UI page. All UI pages must be instances of a class implementing {@link Page}.
     *
     * @param player the user to display the page to
     * @param page the page to display. null closes any currently open page.
     * @param buttons a {@link Buttons} object to apply to this page
     * @param waitForScreen whether to wait until the player closes their current page
     * @return whether this action was successful
     */
    public static boolean open(
            PlayerReference player,
            @Nullable Page page,
            @Nullable Buttons buttons,
            boolean waitForScreen
    ) {
        return AtlantisUI.open(player.entity(), page, buttons, waitForScreen);
    }

    /**
     * Opens a UI page. All UI pages must be instances of a class implementing {@link Page}.
     *
     * @param player the user to display the page to
     * @param page the page to display. null closes any currently open page.
     * @param buttons a {@link Buttons} object to apply to this page
     * @param waitForScreen whether to wait until the player closes their current page
     * @return whether this action was successful
     */
    public static boolean open(
            Player player,
            @Nullable Page page,
            @Nullable Buttons buttons,
            boolean waitForScreen
    ) {
        return AtlantisUI.open(player, page, buttons, waitForScreen, false);
    }

    /**
     * Opens a UI page. All UI pages must be instances of a class implementing {@link Page}. The page is built on the
     * Atlantis thread pool, then installed on the server thread: the open menu closes through the vanilla close path
     * (a replaced Atlantis page runs no close hooks), and the new menu gets a new container ID. If another open or a
     * close for the player comes later, this open is dropped, so the last call wins.
     *
     * @param player the user to display the page to
     * @param page the page to display. {@code null} closes the open Atlantis page, also with {@code waitForScreen}.
     * @param buttons a {@link Buttons} object to apply to this page, also when it waits for the screen
     * @param waitForScreen whether to wait until the player closes their current page
     * @param persistence whether to copy the current page placements and update task states to the new page
     * @return whether this action was successful
     */
    public static boolean open(
            Player player,
            @Nullable Page page,
            @Nullable Buttons buttons,
            boolean waitForScreen,
            boolean persistence
    ) {
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return false;
        }

        if (page == null) {
            return AtlantisUI.close(serverPlayer);
        }

        var uuid = serverPlayer.getUUID();
        if (waitForScreen) {
            AtlantisUI.FUTURE_OPEN.put(uuid, page);

            if (buttons == null) {
                AtlantisUI.WAITING.remove(uuid);
            } else {
                AtlantisUI.WAITING.put(uuid, new Waiting(page, buttons, null));
            }

            return true;
        }

        var sequence = AtlantisUI.nextSequence(uuid);
        var reference = PlayerReference.get(serverPlayer);
        Atlantis.THREAD_POOL.submit(() -> {
            var inventory = AtlantisUI.build(reference, serverPlayer, page, buttons);
            if (inventory == null) {
                AtlantisUI.LOCKED.remove(uuid);
                return;
            }

            inventory.prepareDisplays();
            Concurrency.sync(() -> AtlantisUI.install(serverPlayer, inventory, sequence, persistence));
        });

        return true;
    }

    /**
     * Builds the inventory of a page and emits {@link UEvent#CONSTRUCT_PAGE}. Runs on a pool thread.
     *
     * @param reference the player
     * @param player the player entity
     * @param page the page
     * @param buttons the buttons to use, or {@code null} to collect them from the page
     * @return the inventory, or {@code null} if a listener cancelled the event
     */
    private static @Nullable AtlantisInventoryInternal build(PlayerReference reference, ServerPlayer player, Page page, @Nullable Buttons buttons) {
        var options = page.options(reference);
        var formFactor = options.formFactor();
        var slots = formFactor.hasRows() ? options.rows() * 9 : formFactor.slots();
        var inventory = AtlantisInventoryInternal.create(page, player, buttons, slots);
        var event = Mods.modLoader().event(UEvent.CONSTRUCT_PAGE).emit(
                new PageEventPayload.Construct(reference, page, inventory.buttons(), options)
        );
        if (event.cancelled()) {
            return null;
        }

        inventory.setButtons(event.buttons());
        var chosen = event.options();
        if (chosen != options) {
            var chosenSlots = chosen.formFactor().hasRows() ? chosen.rows() * 9 : chosen.formFactor().slots();
            if (chosenSlots == slots) {
                inventory.setOptions(chosen);
            } else {
                AtlantisLogger.warn("A CONSTRUCT_PAGE listener changed the number of slots of page {} from {} to {}. The number of slots cannot change, so the new options are ignored.", page.getClass().getName(), slots, chosenSlots);
            }
        }

        if (buttons == null) {
            inventory.buttons().applyStartPages(inventory.options());
        }

        return inventory;
    }

    /**
     * Shows the inventory to the player. Runs on the server thread. Does nothing if a later open or close came for
     * the player, or if the player disconnected.
     *
     * @param player the player
     * @param inventory the inventory to show
     * @param sequence the open sequence number of this open
     * @param persistence whether to copy the placements and task states of the open Atlantis page
     */
    private static void install(ServerPlayer player, AtlantisInventoryInternal inventory, long sequence, boolean persistence) {
        if (AtlantisUI.currentSequence(player.getUUID()) != sequence || player.hasDisconnected()) {
            return;
        }

        var old = player.containerMenu;
        if (old instanceof AtlantisContainerMenuInternal oldMenu) {
            if (persistence) {
                inventory.buttons().persist(oldMenu.atlantisInventory().buttons());
                inventory.prepareDisplays();
            }

            oldMenu.setCloseReason(CloseReason.REPLACED);
            player.doCloseContainer();
        } else if (old != player.inventoryMenu) {
            player.closeContainer();
        }

        var containerId = player.getContainerCounter() % 100 + 1;
        player.setContainerCounter(containerId);
        var menu = new AtlantisContainerMenuInternal(inventory, player, containerId);
        player.containerMenu = menu;
        var options = inventory.options();
        player.connection.send(new ClientboundOpenScreenPacket(containerId, options.formFactor().getType(options), inventory.displayName()));
        player.initMenu(menu);
        AtlantisUI.LOCKED.remove(player.getUUID());
        inventory.onUpdate(player, menu);
    }

    /**
     * Opens the same inventory again on the next tick, after the page refused to close. The page keeps its buttons,
     * its pagination and, on a draggable page, its items.
     *
     * @param player the player
     * @param inventory the inventory of the page that refused to close
     */
    @ApiStatus.Internal
    public static void reopen(ServerPlayer player, AtlantisInventoryInternal inventory) {
        AtlantisUI.FUTURE_OPEN.put(player.getUUID(), inventory.page());
        AtlantisUI.WAITING.put(player.getUUID(), new Waiting(inventory.page(), inventory.buttons(), inventory));
    }

    /**
     * Opens each page that waits for a player who has no screen open, with the buttons or the inventory that wait with
     * it. The server tick calls it.
     */
    @ApiStatus.Internal
    public static void openWaitingPages() {
        for (var entry : AtlantisUI.FUTURE_OPEN.entrySet()) {
            var player = PlayerReference.get(entry.getKey()).entity();
            if (player != null && !Mods.modLoader().isFakePlayer(player) && player.containerMenu == player.inventoryMenu) {
                AtlantisUI.openWaiting(player, entry.getValue());
            }
        }
    }

    /**
     * Opens the page that waits for the player, with the buttons or the inventory that wait with it. Runs on the
     * server thread, when the player has no screen open.
     *
     * @param player the player
     * @param page the page from {@link #FUTURE_OPEN}
     */
    private static void openWaiting(ServerPlayer player, Page page) {
        var uuid = player.getUUID();
        AtlantisUI.FUTURE_OPEN.remove(uuid, page);
        var waiting = AtlantisUI.WAITING.remove(uuid);
        if (waiting != null && waiting.page() != page) {
            waiting = null;
        }

        if (waiting != null && waiting.inventory() != null) {
            AtlantisUI.install(player, waiting.inventory(), AtlantisUI.nextSequence(uuid), false);
        } else {
            AtlantisUI.open(player, page, waiting == null ? null : waiting.buttons(), false, false);
        }
    }

    /**
     * Closes the open Atlantis page on the server thread, as {@link CloseReason#FORCED}, and drops the page that waits
     * to open. A vanilla menu or chat that is open then stays open. An open that comes later still opens.
     *
     * @param player the player
     * @return {@code true} if the player is a server player
     */
    public static boolean close(Player player) {
        return AtlantisUI.close(player, null);
    }

    /**
     * Closes the Atlantis page of the player that shows the buttons, if it is still open on the server thread.
     *
     * @param player the player
     * @param buttons the buttons of the page to close, or {@code null} for any Atlantis page
     * @return {@code true} if the player is a server player
     */
    @ApiStatus.Internal
    public static boolean close(Player player, @Nullable Buttons buttons) {
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return false;
        }

        var uuid = serverPlayer.getUUID();
        AtlantisUI.FUTURE_OPEN.remove(uuid);
        AtlantisUI.WAITING.remove(uuid);
        var sequence = AtlantisUI.nextSequence(uuid);
        Concurrency.sync(() -> {
            if (AtlantisUI.currentSequence(uuid) != sequence) {
                return;
            }

            if (serverPlayer.containerMenu instanceof AtlantisContainerMenuInternal menu && (buttons == null || menu.atlantisInventory().shows(buttons))) {
                menu.setCloseReason(CloseReason.FORCED);
                serverPlayer.closeContainer();
            }
        });

        return true;
    }

    /**
     * Runs the action on the server thread with the open Atlantis menu of the player, but only if that menu shows the
     * buttons.
     *
     * @param player the player
     * @param buttons the buttons that the menu must show
     * @param action the action
     */
    @ApiStatus.Internal
    public static void withPage(PlayerReference player, Buttons buttons, Consumer<AtlantisContainerMenuInternal> action) {
        Concurrency.sync(() -> {
            var container = AtlantisUI.currentContainer(player);
            if (container != null && container.atlantisInventory().shows(buttons)) {
                action.accept(container);
            }
        });
    }

    /**
     * Starts a new open or close for the player.
     *
     * @param uuid the UUID of the player
     * @return the sequence number of the new open or close
     */
    private static long nextSequence(UUID uuid) {
        return AtlantisUI.OPEN_SEQUENCE.computeIfAbsent(uuid, key -> new AtomicLong()).incrementAndGet();
    }

    /**
     * @param uuid the UUID of the player
     * @return the sequence number of the last open or close for the player, or {@code 0} if there was none
     */
    private static long currentSequence(UUID uuid) {
        var sequence = AtlantisUI.OPEN_SEQUENCE.get(uuid);
        return sequence == null ? 0 : sequence.get();
    }

    /**
     * Closes the UI page that is currently open. See {@link #close(Player)}.
     *
     * @param player the user to display the page to
     * @return whether this action was successful
     */
    public static boolean close(PlayerReference player) {
        return AtlantisUI.close(player.entity());
    }

    /**
     * Attempts to go to the next page with the pagination system.
     *
     * @param player the user with a page open
     * @return whether this action succeeded
     */
    public static boolean nextPage(PlayerReference player) {
        return AtlantisUI.changePage(player, 0, 1, true);
    }

    /**
     * Attempts to go to the next page with the pagination system.
     *
     * @param player the user with a page open
     * @return whether this action succeeded
     */
    public static boolean nextPage(Player player) {
        return AtlantisUI.changePage(player, 0, 1, true);
    }

    /**
     * Attempts to go to the previous page with the pagination system.
     *
     * @param player the user with a page open
     * @return whether this action succeeded
     */
    public static boolean prevPage(PlayerReference player) {
        return AtlantisUI.changePage(player, 0, -1, true);
    }

    /**
     * Attempts to go to the previous page with the pagination system.
     *
     * @param player the user with a page open
     * @return whether this action succeeded
     */
    public static boolean prevPage(Player player) {
        return AtlantisUI.changePage(player, 0, -1, true);
    }

    /**
     * Attempts to go to the next page with the pagination system.
     *
     * @param player the user with a page open
     * @param looped whether to try to loop around
     * @return whether this action succeeded
     */
    public static boolean nextPage(PlayerReference player, boolean looped) {
        return AtlantisUI.nextPage(player.entity(), 0, looped);
    }

    /**
     * Attempts to go to the next page with the pagination system.
     *
     * @param player the user with a page open
     * @param looped whether to try to loop around
     * @return whether this action succeeded
     */
    public static boolean nextPage(Player player, boolean looped) {
        return AtlantisUI.changePage(player, 0, 1, looped);
    }

    /**
     * Attempts to go to the previous page with the pagination system.
     *
     * @param player the user with a page open
     * @param looped whether to try to loop around
     * @return whether this action succeeded
     */
    public static boolean prevPage(PlayerReference player, boolean looped) {
        return AtlantisUI.prevPage(player.entity(), 0, looped);
    }

    /**
     * Attempts to go to the previous page with the pagination system.
     *
     * @param player the user with a page open
     * @param looped whether to try to loop around
     * @return whether this action succeeded
     */
    public static boolean prevPage(Player player, boolean looped) {
        return AtlantisUI.changePage(player, 0, -1, looped);
    }

    /**
     * Attempts to go to the next page with the pagination system.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to change
     * @return whether this action succeeded
     */
    public static boolean nextPage(PlayerReference player, int groupId) {
        return AtlantisUI.changePage(player, groupId, 1, true);
    }

    /**
     * Attempts to go to the next page with the pagination system.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to change
     * @return whether this action succeeded
     */
    public static boolean nextPage(Player player, int groupId) {
        return AtlantisUI.changePage(player, groupId, 1, true);
    }

    /**
     * Attempts to go to the previous page with the pagination system.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to change
     * @return whether this action succeeded
     */
    public static boolean prevPage(PlayerReference player, int groupId) {
        return AtlantisUI.changePage(player, groupId, -1, true);
    }

    /**
     * Attempts to go to the previous page with the pagination system.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to change
     * @return whether this action succeeded
     */
    public static boolean prevPage(Player player, int groupId) {
        return AtlantisUI.changePage(player, groupId, -1, true);
    }

    /**
     * Attempts to go to the next page with the pagination system.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to change
     * @param looped whether to try to loop around
     * @return whether this action succeeded
     */
    public static boolean nextPage(PlayerReference player, int groupId, boolean looped) {
        return AtlantisUI.nextPage(player.entity(), groupId, looped);
    }

    /**
     * Attempts to go to the next page with the pagination system.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to change
     * @param looped whether to try to loop around
     * @return whether this action succeeded
     */
    public static boolean nextPage(Player player, int groupId, boolean looped) {
        return AtlantisUI.changePage(player, groupId, 1, looped);
    }

    /**
     * Attempts to go to the previous page with the pagination system.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to change
     * @param looped whether to try to loop around
     * @return whether this action succeeded
     */
    public static boolean prevPage(PlayerReference player, int groupId, boolean looped) {
        return AtlantisUI.prevPage(player.entity(), groupId, looped);
    }

    /**
     * Attempts to go to the previous page with the pagination system.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to change
     * @param looped whether to try to loop around
     * @return whether this action succeeded
     */
    public static boolean prevPage(Player player, int groupId, boolean looped) {
        return AtlantisUI.changePage(player, groupId, -1, looped);
    }

    /**
     * Attempts to change the page with the pagination system.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to change
     * @param change the number of pages to change
     * @param looped whether to try to loop around
     * @return whether this action succeeded
     */
    public static boolean changePage(PlayerReference player, int groupId, int change, boolean looped) {
        return AtlantisUI.changePage(player.entity(), groupId, change, looped);
    }

    /**
     * Attempts to change the page with the pagination system.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to change
     * @param change the number of pages to change
     * @param looped whether to try to loop around
     * @return whether this action succeeded
     */
    public static boolean changePage(Player player, int groupId, int change, boolean looped) {
        var container = AtlantisUI.currentContainer(player);
        return container != null && AtlantisUI.changePage(container, groupId, change, looped);
    }

    /**
     * Changes the page of a group of the menu.
     *
     * @param container the menu
     * @param groupId the pagination group to change
     * @param change the number of pages to change
     * @param looped whether to try to loop around
     * @return whether this action succeeded
     */
    @ApiStatus.Internal
    public static boolean changePage(AtlantisContainerMenuInternal container, int groupId, int change, boolean looped) {
        var group = container.atlantisInventory().group(groupId);
        var nextPage = looped ? group.resolvePage(group.currentPageId() + change) : group.currentPageId() + change;
        if (nextPage >= 0 && nextPage < group.pageCount()) {
            AtlantisUI.showPage(container, group, nextPage);
            return true;
        }
        return false;
    }

    /**
     * Attempts to set the page directly with the pagination system.
     *
     * @param player the user with a page open
     * @param pageId the page to switch to
     * @return whether this action succeeded
     */
    public static boolean setPage(PlayerReference player, int pageId) {
        return AtlantisUI.setPage(player.entity(), 0, pageId);
    }

    /**
     * Attempts to set the page directly with the pagination system.
     *
     * @param player the user with a page open
     * @param pageId the page to switch to
     * @return whether this action succeeded
     */
    public static boolean setPage(Player player, int pageId) {
        return AtlantisUI.setPage(player, 0, pageId);
    }

    /**
     * Attempts to set the page directly with the pagination system.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to switch in
     * @param pageId the page to switch to
     * @return whether this action succeeded
     */
    public static boolean setPage(PlayerReference player, int groupId, int pageId) {
        return AtlantisUI.setPage(player.entity(), groupId, pageId);
    }

    /**
     * Attempts to set the page directly with the pagination system.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to switch in
     * @param pageId the page to switch to
     * @return whether this action succeeded
     */
    public static boolean setPage(Player player, int groupId, int pageId) {
        var container = AtlantisUI.currentContainer(player);
        return container != null && AtlantisUI.setPage(container, groupId, pageId);
    }

    /**
     * Sets the page of a group of the menu.
     *
     * @param container the menu
     * @param groupId the pagination group to switch in
     * @param pageId the page to switch to
     * @return whether this action succeeded
     */
    @ApiStatus.Internal
    public static boolean setPage(AtlantisContainerMenuInternal container, int groupId, int pageId) {
        var group = container.atlantisInventory().group(groupId);
        var nextPage = group.resolvePage(pageId);
        if (nextPage >= 0 && nextPage < group.pageCount()) {
            AtlantisUI.showPage(container, group, nextPage);
            return true;
        }
        return false;
    }

    /**
     * Sets the current page of a group and marks the menu for an update. If the page of group 0 changes and the page
     * has a page title, the update also sends the title.
     *
     * @param container the menu
     * @param group the group of the menu
     * @param page the page to show, in the range of the pages of the group
     */
    private static void showPage(AtlantisContainerMenuInternal container, Buttons.ButtonPageGroup group, int page) {
        var inventory = container.atlantisInventory();
        var titled = group == inventory.buttons().baseGroup()
                && inventory.options().hasPageTitle()
                && group.resolvePage(group.currentPageId()) != page;
        group.setCurrentPage(page);
        if (titled) {
            container.updateTitle();
        } else {
            container.updateDisplay(true);
        }
    }

    /**
     * Sends a new title for the open page. The page stays open, and keeps its buttons and current pages. The title
     * replaces the page title of {@link PageOptions.Builder#pageTitle}.
     *
     * @param player the user with a page open
     * @param title the title, converted to {@link Text} with {@link TextUtils#asText}
     * @param <T> the type of the title
     * @return {@code true} if the player has an Atlantis page open
     */
    public static <T> boolean setTitle(PlayerReference player, T title) {
        return AtlantisUI.setTitle(player.entity(), title);
    }

    /**
     * Sends a new title for the open page. The page stays open, and keeps its buttons and current pages. The title
     * replaces the page title of {@link PageOptions.Builder#pageTitle}.
     *
     * @param player the user with a page open
     * @param title the title, converted to {@link Text} with {@link TextUtils#asText}
     * @param <T> the type of the title
     * @return {@code true} if the player has an Atlantis page open
     */
    public static <T> boolean setTitle(Player player, T title) {
        var container = AtlantisUI.currentContainer(player);
        if (container == null) {
            return false;
        }

        var inventory = container.atlantisInventory();
        inventory.setOptions(inventory.options().toBuilder().title(title).pageTitle(null).build());
        container.updateTitle();
        return true;
    }

    /**
     * Returns whether a next page exists.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to check
     * @return whether a next page exists
     */
    public static boolean hasNextPage(PlayerReference player, int groupId) {
        return AtlantisUI.hasNextPage(player.entity(), groupId);
    }

    /**
     * Returns whether a next page exists.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to check
     * @return whether a next page exists
     */
    public static boolean hasNextPage(Player player, int groupId) {
        var container = AtlantisUI.currentContainer(player);
        if (container == null) {
            return false;
        }

        var group = container.atlantisInventory().group(groupId);
        var nextPage = group.currentPageId() + 1;
        return nextPage < group.pageCount();
    }

    /**
     * Returns whether a previous page exists.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to check
     * @return whether a previous page exists
     */
    public static boolean hasPrevPage(PlayerReference player, int groupId) {
        return AtlantisUI.hasPrevPage(player.entity(), groupId);
    }

    /**
     * Returns whether a previous page exists.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to check
     * @return whether a previous page exists
     */
    public static boolean hasPrevPage(Player player, int groupId) {
        var container = AtlantisUI.currentContainer(player);
        if (container == null) {
            return false;
        }
        return container.atlantisInventory().group(groupId).currentPageId() > 0;
    }

    /**
     * Returns the current page of a player.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to check
     * @return their current page
     */
    public static int currentPage(PlayerReference player, int groupId) {
        return AtlantisUI.currentPage(player.entity(), groupId);
    }

    /**
     * Returns the current page of a player.
     *
     * @param player the user with a page open
     * @param groupId the pagination group to check
     * @return their current page
     */
    public static int currentPage(Player player, int groupId) {
        var container = AtlantisUI.currentContainer(player);
        if (container == null) {
            return -1;
        }
        return container.atlantisInventory().group(groupId).currentPageId();
    }

    /**
     * Returns the current AtlantisUI container of a player, if present.
     *
     * @param player the user with a page open
     * @return current AtlantisUI container
     */
    public static @Nullable AtlantisContainerMenuInternal currentContainer(PlayerReference player) {
        return AtlantisUI.currentContainer(player.entity());
    }

    /**
     * Returns the current AtlantisUI container of a player, if present.
     *
     * @param player the user with a page open
     * @return current AtlantisUI container
     */
    public static @Nullable AtlantisContainerMenuInternal currentContainer(Player player) {
        if (player instanceof ServerPlayer && player.containerMenu instanceof AtlantisContainerMenuInternal menu) {
            return menu;
        }
        return null;
    }

    /**
     * Attempts to update a property of a page, for example a progress bar.
     *
     * @param player the user who sees the page
     * @param element the ID of the property to update
     * @param value the value to set the property to
     */
    public static void setProperty(PlayerReference player, int element, int value) {
        AtlantisUI.setProperty(player.entity(), element, value);
    }

    /**
     * Attempts to update a property of a page, for example a progress bar.
     *
     * @param player the user who sees the page
     * @param element the ID of the property to update
     * @param value the value to set the property to
     */
    public static void setProperty(Player player, int element, int value) {
        if (player instanceof ServerPlayer serverPlayer && player.containerMenu instanceof AtlantisContainerMenuInternal menu) {
            serverPlayer.connection.send(new ClientboundContainerSetDataPacket(menu.containerId, element, value));
        }
    }

    /**
     * Holds a page that waits to open, with the buttons or the inventory to open it with.
     *
     * @param page the page
     * @param buttons the buttons to open the page with, or {@code null} to collect new buttons
     * @param inventory the inventory to show again, or {@code null} to build a new one
     */
    private record Waiting(Page page, @Nullable Buttons buttons, @Nullable AtlantisInventoryInternal inventory) {}

    /**
     * Creates an anonymous page.
     *
     * @param options the options of the page
     * @param buttons the buttons to add to the page
     * @return the page
     */
    public static Page createPage(final PageOptions options, final Button... buttons) {

        return new Page() {
            @Override
            public PageOptions options(PlayerReference player) {
                return options;
            }

            @Override
            public void addButtons(PlayerReference player, ButtonCollector buttonsOut) {
                buttonsOut.collect(Lists.newArrayList(buttons));
            }
        };
    }
}