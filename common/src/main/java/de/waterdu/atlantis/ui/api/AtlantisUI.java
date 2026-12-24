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
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.button.Click;
import de.waterdu.atlantis.ui.api.button.ConfirmedButtons;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.ui.editor.EditorHistory;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.ui.internal.AtlantisContainerMenuInternal;
import de.waterdu.atlantis.ui.internal.AtlantisInventoryInternal;
import de.waterdu.atlantis.ui.internal.Buttons;
import de.waterdu.atlantis.ui.internal.ClickLocks;
import de.waterdu.atlantis.ui.internal.CloseReason;
import de.waterdu.atlantis.ui.internal.CreativeSlotGuard;
import de.waterdu.atlantis.ui.internal.InventoryListener;
import de.waterdu.atlantis.util.concurrency.Concurrency;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.Text;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.network.protocol.game.ClientboundContainerSetDataPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.VisibleForTesting;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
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
     * Players whose button presses have no effect. A button press adds the player. The player leaves the set when the
     * handlers of the click ended and a display update that started after that was sent, or when another page opens. A
     * handler that runs for more than 30 seconds no longer locks the page.
     */
    public static final Set<UUID> LOCKED = Sets.newConcurrentHashSet();
    /**
     * Pages that open when the player has no other screen open. The server tick opens and removes them.
     */
    private static final Map<UUID, Waiting> WAITING = new ConcurrentHashMap<>();
    /**
     * Inventories of pages that wait no longer, which end on the server thread.
     */
    private static final Map<UUID, Queue<AtlantisInventoryInternal>> ENDING = new ConcurrentHashMap<>();
    /**
     * The sequence number of the last open or close for each player, from {@link #SEQUENCE}.
     */
    private static final Map<UUID, Long> OPEN_SEQUENCE = new ConcurrentHashMap<>();
    private static final AtomicLong SEQUENCE = new AtomicLong();
    /**
     * The sequence numbers of the opens whose pages are built now.
     */
    private static final Map<UUID, Long> OPENING = new ConcurrentHashMap<>();
    /**
     * The last teardown of each addon, as a value of {@link #TEARDOWN_COUNT}.
     */
    private static final Map<String, Long> TEARDOWNS = new ConcurrentHashMap<>();
    private static final AtomicLong TEARDOWN_COUNT = new AtomicLong();
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);

    private AtlantisUI() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Closes every open page of the addon at once, and drops the pages of the addon that wait to open or are built now.
     * A page belongs to the addon if the addon owns the page class, or a click handler, click guard or update task of
     * one of its buttons, or if the addon opened a page whose class belongs to no addon, such as a page of
     * {@link #createPage}. An editor kit page belongs to the addon in {@link EditorPage#ownerAddonId()}. The close
     * hooks of the pages run, as at each forced close. Call it on the server thread, before the teardown of the addon.
     *
     * @param addonId the ID of the addon
     * @return the number of closed and dropped pages
     */
    public static int closeOwnedBy(String addonId) {
        var count = 0;
        var server = Mods.modLoader().server();
        if (server != null) {
            for (var player : List.copyOf(server.getPlayerList().getPlayers())) {
                var container = AtlantisUI.currentContainer(player);
                if (container != null && AtlantisUI.isOwnedBy(addonId, container.atlantisInventory())) {
                    container.setCloseReason(CloseReason.FORCED);
                    player.closeContainer();
                    ClickLocks.release(player.getUUID());
                    count++;
                }
            }
        }

        for (var entry : AtlantisUI.WAITING.entrySet()) {
            var waiting = entry.getValue();
            if (waiting.isOwnedBy(addonId) && AtlantisUI.WAITING.remove(entry.getKey(), waiting)) {
                AtlantisUI.endWaiting(entry.getKey(), waiting);
                count++;
            }
        }

        ClickLocks.releaseOwnedBy(addonId);
        AtlantisUI.TEARDOWNS.put(addonId, AtlantisUI.TEARDOWN_COUNT.incrementAndGet());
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
        for (var waiting : AtlantisUI.WAITING.values()) {
            if (waiting.isOwnedBy(addonId)) {
                count++;
            }
        }

        var server = Mods.modLoader().server();
        if (server != null) {
            for (var player : server.getPlayerList().getPlayers()) {
                var container = AtlantisUI.currentContainer(player);
                if (container != null && AtlantisUI.isOwnedBy(addonId, container.atlantisInventory())) {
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
        var waiting = AtlantisUI.WAITING.get(uuid);
        return waiting == null ? null : waiting.page();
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
     * The open page and a page of another kind that waits stay. A page that refused to close and waits to open again
     * ends: {@link Page#onChanged} and {@link Page#afterClose} run on the server thread. Call it on the server thread,
     * so that the page cannot open in the same tick.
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
     * Removes the page that waits to open for the player if the filter accepts it, with the buttons that wait with that
     * page, and ends the inventory that waits with it.
     *
     * @param uuid the UUID of the player
     * @param filter accepts the page to remove
     * @return {@code true} if a page was removed
     */
    private static boolean dropWaiting(UUID uuid, Predicate<? super Page> filter) {
        var waiting = AtlantisUI.WAITING.get(uuid);
        if (waiting == null || !filter.test(waiting.page()) || !AtlantisUI.WAITING.remove(uuid, waiting)) {
            return false;
        }

        AtlantisUI.endWaiting(uuid, waiting);
        return true;
    }

    /**
     * Makes a page wait to open. The page that waited before is dropped and ends.
     *
     * @param uuid the UUID of the player
     * @param waiting the page that waits
     */
    private static void queue(UUID uuid, Waiting waiting) {
        AtlantisUI.endWaiting(uuid, AtlantisUI.WAITING.put(uuid, waiting));
    }

    /**
     * Ends a page that waits no longer and will not open again. A page that was never open has no inventory and needs
     * no end. Each way that drops a waiting page comes here. On the server thread, the page ends at once. On another
     * thread, it ends in the next task of the server thread, or at the logout, the death or the removal of the player if
     * that comes first.
     *
     * @param uuid the UUID of the player
     * @param waiting the page, which is no longer in {@link #WAITING}, or {@code null}
     */
    private static void endWaiting(UUID uuid, @Nullable Waiting waiting) {
        if (waiting == null || waiting.inventory() == null) {
            return;
        }

        var server = Mods.modLoader().server();
        if (server == null || server.isSameThread()) {
            waiting.inventory().end();
            return;
        }

        AtlantisUI.ENDING.computeIfAbsent(uuid, key -> new ConcurrentLinkedQueue<>()).add(waiting.inventory());
        server.execute(() -> {
            AtlantisUI.endQueued(uuid);
            waiting.inventory().end();
        });
    }

    /**
     * Ends the inventories in {@link #ENDING} of the player. Runs on the server thread.
     *
     * @param uuid the UUID of the player
     */
    private static void endQueued(UUID uuid) {
        var queue = AtlantisUI.ENDING.get(uuid);
        if (queue == null) {
            return;
        }

        AtlantisInventoryInternal inventory;
        while ((inventory = queue.poll()) != null) {
            inventory.end();
        }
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

        AtlantisUI.WAITING.put(player.uuid(), new Waiting(page, null, null, Opener.of(page)));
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
     * Checks if the page of the inventory belongs to the addon.
     *
     * @param addonId the ID of the addon
     * @param inventory the inventory
     * @return {@code true} if the page, a button or the open of the page belongs to the addon
     */
    private static boolean isOwnedBy(String addonId, AtlantisInventoryInternal inventory) {
        return addonId.equals(inventory.owner()) || AtlantisUI.isOwnedBy(addonId, inventory.page(), inventory.buttons());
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
                    AtlantisUI.onPlayerLogout(player);
                }
                return InteractionResult.PASS;
            });
        }
    }

    /**
     * Ends the pages of a player that logs out, then forgets the UI state of the player. The open page closes as
     * {@link CloseReason#FORCED}, so it cannot refuse, and a page that waits to open again ends. The logout calls it
     * before it writes the player data and before vanilla saves and removes the player, so the close hooks still have
     * the player entity, and what they change is saved. It also runs at {@link UEvent#LOG_OUT}, for a page that opened
     * since then.
     *
     * @param player the player that logs out
     */
    @ApiStatus.Internal
    public static void onPlayerLogout(ServerPlayer player) {
        var uuid = player.getUUID();
        if (player.containerMenu instanceof AtlantisContainerMenuInternal menu) {
            menu.setCloseReason(CloseReason.FORCED);
            player.doCloseContainer();
        }

        AtlantisUI.endWaiting(uuid, AtlantisUI.WAITING.remove(uuid));
        AtlantisUI.endQueued(uuid);
        AtlantisUI.WAITING.remove(uuid);
        AtlantisUI.ENDING.remove(uuid);
        AtlantisUI.OPEN_SEQUENCE.remove(uuid);
        ClickLocks.release(uuid);
        CreativeSlotGuard.forget(uuid);
        ConfirmedButtons.forget(uuid);
    }

    /**
     * Ends the pages of another entity of the same account that is still in the world, when two logins of the account
     * finished at the same time. Call it while the {@link PlayerReference} still points to the older entity, so that the
     * page gives its items back to the inventory that they came from.
     *
     * @param player the player that logs in
     */
    @ApiStatus.Internal
    public static void onPlayerLogin(ServerPlayer player) {
        var server = Mods.modLoader().server();
        if (server == null) {
            return;
        }

        for (var other : List.copyOf(server.getPlayerList().getPlayers())) {
            if (other != player && other.getUUID().equals(player.getUUID())) {
                AtlantisUI.onPlayerLogout(other);
            }
        }
    }

    /**
     * Ends the draggable pages of a player that dies, before the player drops the inventory, so that items that the close
     * hooks give back drop with the inventory or stay with {@code keepInventory}. The page cannot refuse. Another page
     * stays open behind the death screen, and closes in {@link #onPlayerRemoved} at the respawn.
     *
     * @param player the player that dies
     */
    @ApiStatus.Internal
    public static void onPlayerDeath(ServerPlayer player) {
        AtlantisUI.endPages(player, AtlantisInventoryInternal::isDraggable);
    }

    /**
     * Ends every page of a player that sees the end credits, also a page that refuses, because the player entity is in no
     * level until the credits end.
     *
     * @param player the player
     */
    @ApiStatus.Internal
    public static void onPlayerCredits(ServerPlayer player) {
        AtlantisUI.endPages(player, inventory -> true);
    }

    /**
     * Ends the open page and the page that waits to open again, as {@link CloseReason#FORCED}. A page that a close hook
     * opens at once, such as a question, does not open.
     *
     * @param player the player
     * @param filter accepts the inventories of the pages to end
     */
    private static void endPages(ServerPlayer player, Predicate<AtlantisInventoryInternal> filter) {
        var uuid = player.getUUID();
        var sequence = AtlantisUI.currentSequence(uuid);
        AtlantisUI.endQueued(uuid);
        if (player.containerMenu instanceof AtlantisContainerMenuInternal menu && filter.test(menu.atlantisInventory())) {
            menu.setCloseReason(CloseReason.FORCED);
            player.closeContainer();
        }

        var waiting = AtlantisUI.WAITING.get(uuid);
        if (waiting != null && waiting.inventory() != null && filter.test(waiting.inventory()) && AtlantisUI.WAITING.remove(uuid, waiting)) {
            AtlantisUI.endWaiting(uuid, waiting);
        }

        if (AtlantisUI.currentSequence(uuid) != sequence) {
            AtlantisUI.nextSequence(uuid);
        }
    }

    /**
     * Closes the page of a player whose entity leaves its level, for a respawn or a dimension change, before the entity is
     * marked as removed. Vanilla closes the menu too, but only after that. The page can refuse, and then opens again when
     * the player is back in a level. For each other reason, such as a second login of the account, the entity does not come
     * back, so the page cannot refuse, and a page that waits ends too.
     *
     * @param player the player
     * @param reason the reason of the removal
     */
    @ApiStatus.Internal
    public static void onPlayerRemoved(ServerPlayer player, Entity.RemovalReason reason) {
        var uuid = player.getUUID();
        var forced = reason != Entity.RemovalReason.KILLED && reason != Entity.RemovalReason.CHANGED_DIMENSION;
        AtlantisUI.endQueued(uuid);
        if (player.containerMenu instanceof AtlantisContainerMenuInternal menu) {
            if (forced) {
                menu.setCloseReason(CloseReason.FORCED);
            }

            player.doCloseContainer();
        }

        if (forced) {
            AtlantisUI.endWaiting(uuid, AtlantisUI.WAITING.remove(uuid));
        }
    }

    /**
     * Gets the current entity of a player. A respawn replaces the entity, so work that ends later must not use the
     * entity that it started with.
     *
     * @param uuid the UUID of the player
     * @return the entity, or {@code null} if the player is offline or its entity is in no level
     */
    private static @Nullable ServerPlayer onlinePlayer(UUID uuid) {
        var server = Mods.modLoader().server();
        var player = server == null ? null : server.getPlayerList().getPlayer(uuid);
        return player == null || player.hasDisconnected() || player.isRemoved() ? null : player;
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
     * Updates a UI page. Keeps the page and group positions and updates the button contents, if the open menu shows the
     * same page object, or a page of the same class that is not an {@link EditorPage}. Otherwise, the start pages show.
     * It opens the page also if the player closed it or opened another page in the meantime, so use {@link
     * #refresh(PlayerReference, Page)} in update tasks and in work that ends later. A double click stays one across an
     * update, but not across {@link #open(PlayerReference, Page)} with a new page object.
     *
     * @param player the user to display the page to
     * @param page the page to display. null closes any currently open page.
     * @return whether this action was successful
     */
    public static boolean update(PlayerReference player, @Nullable Page page) {
        return AtlantisUI.open(player.entity(), page, null, false, true);
    }

    /**
     * Updates a UI page. Keeps the page and group positions and updates the button contents. See
     * {@link #update(PlayerReference, Page)}.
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

        var uuid = serverPlayer.getUUID();
        var sequence = AtlantisUI.currentSequence(uuid);
        var reference = PlayerReference.get(serverPlayer);
        var opener = Opener.of(page);
        Atlantis.THREAD_POOL.submit(() -> {
            var inventory = AtlantisUI.build(reference, serverPlayer, page, null);
            if (inventory == null) {
                return;
            }

            inventory.prepareDisplays();
            Concurrency.sync(() -> {
                var current = AtlantisUI.onlinePlayer(uuid);
                if (current != null && AtlantisUI.shows(current, page)) {
                    AtlantisUI.install(uuid, inventory, sequence, true, opener);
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
     * (a replaced Atlantis page gets only {@link Page#onChanged}, if it is draggable), and the new menu gets a new
     * container ID. If another open or a close for the player comes later, this open is dropped, so the last call wins.
     * The page opens for the entity that the player has then, also if the player respawned in the meantime. A draggable
     * page does not open for a dead player, but waits for the respawn. With {@code waitForScreen}, the page takes the
     * place of the page that waited before, which ends as in {@link #dropWaiting(PlayerReference, Predicate)}.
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
        var opener = Opener.of(page);
        if (waitForScreen) {
            AtlantisUI.queue(uuid, new Waiting(page, buttons, null, opener));
            return true;
        }

        AtlantisUI.openNow(serverPlayer, page, buttons, persistence, opener);
        return true;
    }

    /**
     * Builds the page on the pool, then shows it on the server thread.
     *
     * @param player the player
     * @param page the page
     * @param buttons the buttons to use, or {@code null} to collect them from the page
     * @param persistence whether to copy the placements and task states of the open Atlantis page
     * @param opener what opened the page
     */
    private static void openNow(ServerPlayer player, Page page, @Nullable Buttons buttons, boolean persistence, Opener opener) {
        var uuid = player.getUUID();
        var sequence = AtlantisUI.nextSequence(uuid);
        var reference = PlayerReference.get(player);
        AtlantisUI.OPENING.put(uuid, sequence);
        Atlantis.THREAD_POOL.submit(() -> {
            var built = false;
            try {
                var inventory = AtlantisUI.build(reference, player, page, buttons);
                if (inventory != null) {
                    inventory.prepareDisplays();
                    Concurrency.sync(() -> {
                        try {
                            AtlantisUI.install(uuid, inventory, sequence, persistence, opener);
                        } finally {
                            AtlantisUI.OPENING.remove(uuid, sequence);
                        }
                    });
                    built = true;
                }
            } finally {
                if (!built) {
                    AtlantisUI.OPENING.remove(uuid, sequence);
                    Concurrency.sync(() -> ClickLocks.releaseEnded(uuid));
                }
            }
        });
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
     * Shows the inventory to the player. Runs on the server thread. Does nothing if a later open or close came for the
     * player, if the player is offline, or if the addon of the page was torn down since the open. If the open menu shows the
     * same page, the new menu keeps its last click, so that the second click of a double click stays one after an update.
     *
     * @param uuid the UUID of the player
     * @param inventory the inventory to show
     * @param sequence the open sequence number of this open
     * @param persistence whether to copy the placements and task states of the open Atlantis page
     * @param opener what opened the page
     * @return {@code true} if the page opened or waits for the respawn
     */
    private static boolean install(UUID uuid, AtlantisInventoryInternal inventory, long sequence, boolean persistence, Opener opener) {
        var player = AtlantisUI.onlinePlayer(uuid);
        if (player == null || AtlantisUI.currentSequence(uuid) != sequence || opener.isTornDown(inventory)) {
            return false;
        }

        if (inventory.isDraggable() && player.isDeadOrDying()) {
            AtlantisUI.queue(uuid, new Waiting(inventory.page(), inventory.buttons(), null, opener));
            return true;
        }

        var old = player.containerMenu;
        Click lastClick = null;
        if (old instanceof AtlantisContainerMenuInternal oldMenu) {
            var previous = oldMenu.atlantisInventory();
            if (persistence && AtlantisUI.continues(previous.page(), inventory.page())) {
                inventory.buttons().persist(previous.buttons());
                inventory.prepareDisplays();
                inventory.keepContainerIds(previous);
                lastClick = oldMenu.lastClick();
            }

            if (previous.page() == inventory.page()) {
                inventory.keepPresses(previous);
                inventory.keepContainerIds(previous);
                lastClick = oldMenu.lastClick();
            }

            oldMenu.setCloseReason(CloseReason.REPLACED);
            player.doCloseContainer();
        } else if (old != player.inventoryMenu) {
            player.closeContainer();
        }

        inventory.setOwner(opener.addonId());
        var containerId = player.getContainerCounter() % 100 + 1;
        player.setContainerCounter(containerId);
        inventory.addContainerId(containerId);
        var menu = new AtlantisContainerMenuInternal(inventory, player, containerId);
        menu.keepLastClick(lastClick);
        player.containerMenu = menu;
        var options = inventory.options();
        player.connection.send(new ClientboundOpenScreenPacket(containerId, options.formFactor().getType(options), inventory.displayName()));
        player.initMenu(menu);
        ClickLocks.releaseFor(uuid, inventory.page());
        inventory.onUpdate(player, menu);
        ChatPrompt.onPageOpened(uuid);
        return true;
    }

    /**
     * Checks if an update can copy the placements of the open page. The page is the same object, or a new object of the
     * same class. Two objects of a page class of the editor kit edit different values, so they are different pages.
     *
     * @param old the open page
     * @param page the page that takes its place
     * @return {@code true} if the new page continues the open page
     */
    private static boolean continues(Page old, Page page) {
        return old == page || !(page instanceof EditorPage) && old.getClass() == page.getClass();
    }

    /**
     * Opens the same inventory again on the next tick, after the page refused to close. The page keeps its buttons,
     * its pagination and, on a draggable page, its items. The page that waited before ends. If a close hook opened
     * another page, such as a question, the page waits until that page closes.
     *
     * @param player the player
     * @param inventory the inventory of the page that refused to close
     */
    @ApiStatus.Internal
    public static void reopen(ServerPlayer player, AtlantisInventoryInternal inventory) {
        AtlantisUI.queue(player.getUUID(), new Waiting(inventory.page(), inventory.buttons(), inventory, new Opener(inventory.owner(), AtlantisUI.TEARDOWN_COUNT.get())));
    }

    /**
     * Opens each page that waits for a living player who has no screen open, with the buttons or the inventory that wait
     * with it. A page that is built now for the player comes first, so the waiting page stays until that page closes. The
     * server tick calls it.
     */
    @ApiStatus.Internal
    public static void openWaitingPages() {
        for (var entry : AtlantisUI.WAITING.entrySet()) {
            var uuid = entry.getKey();
            var player = PlayerReference.get(uuid).entity();
            if (player == null || Mods.modLoader().isFakePlayer(player) || player.isDeadOrDying() || player.containerMenu != player.inventoryMenu) {
                continue;
            }

            var opening = AtlantisUI.OPENING.get(uuid);
            if (opening == null || opening != AtlantisUI.currentSequence(uuid)) {
                AtlantisUI.openWaiting(player, entry.getValue());
            }
        }
    }

    /**
     * Opens the page that waits for the player, with the buttons or the inventory that wait with it. Runs on the
     * server thread, when the player has no screen open.
     *
     * @param player the player
     * @param waiting the page that waits
     */
    private static void openWaiting(ServerPlayer player, Waiting waiting) {
        var uuid = player.getUUID();
        if (!AtlantisUI.WAITING.remove(uuid, waiting)) {
            return;
        }

        if (waiting.inventory() == null) {
            AtlantisUI.openNow(player, waiting.page(), waiting.buttons(), false, waiting.opener());
        } else if (!AtlantisUI.install(uuid, waiting.inventory(), AtlantisUI.nextSequence(uuid), false, waiting.opener())) {
            AtlantisUI.endWaiting(uuid, waiting);
        }
    }

    /**
     * Closes the open Atlantis page on the server thread, as {@link CloseReason#FORCED}, and drops the page that waits
     * to open, as {@link #dropWaiting(PlayerReference, Predicate)} does. A vanilla menu or chat that is open then stays
     * open. An open that comes later still opens.
     *
     * @param player the player
     * @return {@code true} if the player is a server player
     */
    public static boolean close(Player player) {
        return AtlantisUI.close(player, null);
    }

    /**
     * Closes the Atlantis page of the player that shows the buttons, if it is still open on the server thread, then drops
     * the page that waits to open. If the page is not open now, it does nothing, so a late call changes nothing on a newer
     * page. A page that a close hook opens, also a hook of the dropped page, comes later than this close, so it opens.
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
        var container = AtlantisUI.currentContainer(PlayerReference.get(serverPlayer));
        if (buttons != null && (container == null || !container.atlantisInventory().shows(buttons))) {
            return true;
        }

        var sequence = AtlantisUI.nextSequence(uuid);
        var waiting = AtlantisUI.WAITING.remove(uuid);
        if (waiting != null && waiting.inventory() != null) {
            AtlantisUI.ENDING.computeIfAbsent(uuid, key -> new ConcurrentLinkedQueue<>()).add(waiting.inventory());
        }

        Concurrency.sync(() -> {
            AtlantisUI.closeOpen(uuid, buttons, sequence);
            if (waiting != null && waiting.inventory() != null) {
                AtlantisUI.endQueued(uuid);
                waiting.inventory().end();
            }
        });

        return true;
    }

    /**
     * Closes the open Atlantis page of the player as {@link CloseReason#FORCED}, unless another open or close came after
     * the sequence number.
     *
     * @param uuid the UUID of the player
     * @param buttons the buttons of the page to close, or {@code null} for any Atlantis page
     * @param sequence the sequence number of the close
     */
    private static void closeOpen(UUID uuid, @Nullable Buttons buttons, long sequence) {
        var player = AtlantisUI.onlinePlayer(uuid);
        if (player == null || AtlantisUI.currentSequence(uuid) != sequence) {
            return;
        }

        if (player.containerMenu instanceof AtlantisContainerMenuInternal menu && (buttons == null || menu.atlantisInventory().shows(buttons))) {
            menu.setCloseReason(CloseReason.FORCED);
            player.closeContainer();
        }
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
     * Starts a new open or close for the player. The number is new for the server, so an open from before a logout never
     * matches one after the next login.
     *
     * @param uuid the UUID of the player
     * @return the sequence number of the new open or close
     */
    private static long nextSequence(UUID uuid) {
        return AtlantisUI.OPEN_SEQUENCE.compute(uuid, (key, last) -> AtlantisUI.SEQUENCE.incrementAndGet());
    }

    /**
     * @param uuid the UUID of the player
     * @return the sequence number of the last open or close for the player, or {@code 0} if there was none
     */
    private static long currentSequence(UUID uuid) {
        return AtlantisUI.OPEN_SEQUENCE.getOrDefault(uuid, 0L);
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

        AtlantisUI.setTitle(container, title);
        return true;
    }

    /**
     * Sends a new title for the menu. See {@link #setTitle(PlayerReference, Object)}.
     *
     * @param container the menu
     * @param title the title, converted to {@link Text} with {@link TextUtils#asText}
     */
    @ApiStatus.Internal
    public static void setTitle(AtlantisContainerMenuInternal container, Object title) {
        var inventory = container.atlantisInventory();
        inventory.setOptions(inventory.options().toBuilder().title(title).pageTitle(null).build());
        container.updateTitle();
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
     * @param inventory the inventory of a page that refused to close, to show again, or {@code null} to build a new one
     * @param opener what opened the page
     */
    private record Waiting(Page page, @Nullable Buttons buttons, @Nullable AtlantisInventoryInternal inventory, Opener opener) {

        /**
         * Checks if the page belongs to the addon.
         *
         * @param addonId the ID of the addon
         * @return {@code true} if the page, a button or the open of the page belongs to the addon
         */
        private boolean isOwnedBy(String addonId) {
            return addonId.equals(this.opener.addonId()) || AtlantisUI.isOwnedBy(addonId, this.page, this.inventory == null ? this.buttons : this.inventory.buttons());
        }
    }

    /**
     * Tells which addon a page belongs to, and when it was opened, so that a page does not open after the teardown of
     * its addon.
     *
     * @param addonId the ID of the addon that owns the page, else of the addon that opened it, or {@code null}
     * @param teardowns the value of {@link #TEARDOWN_COUNT} when the page was opened
     */
    private record Opener(@Nullable String addonId, long teardowns) {

        /**
         * Finds the addon of a page that opens now.
         *
         * @param page the page
         * @return the opener
         */
        private static Opener of(Page page) {
            var teardowns = AtlantisUI.TEARDOWN_COUNT.get();
            var owner = AddonOwnership.ownerOfObject(page);
            if (owner == null && page instanceof EditorPage editor) {
                owner = editor.ownerAddonId();
            }
            return new Opener(owner == null ? AddonOwnership.callerAddon() : owner, teardowns);
        }

        /**
         * Checks if an addon that the page belongs to was torn down since the open.
         *
         * @param inventory the inventory of the page
         * @return {@code true} if the page must not open
         */
        private boolean isTornDown(AtlantisInventoryInternal inventory) {
            for (var entry : AtlantisUI.TEARDOWNS.entrySet()) {
                if (entry.getValue() > this.teardowns && (entry.getKey().equals(this.addonId) || AtlantisUI.isOwnedBy(entry.getKey(), inventory))) {
                    return true;
                }
            }

            return false;
        }
    }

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