package de.waterdu.atlantis.gametest.ui;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.button.Click;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.ui.internal.AtlantisContainerMenuInternal;
import de.waterdu.atlantis.ui.internal.AtlantisInventoryInternal;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * The ways that a page ends: the close hooks run once, while the player entity is valid and before the player is saved,
 * and a page that opens late opens for the current player entity or not at all. The timeout covers the waits for the
 * Atlantis thread pool, as in {@link AtlantisUIGameTest}.
 */
public final class PageEndGameTest {

    private static final String BATCH = "atlantis_page_end";
    private static final int TIMEOUT = 200000;
    private static final int COUNT = 5;
    private static final List<String> ENDED = List.of("onClose", "onChanged", "afterClose");

    /**
     * Prevents instantiation.
     */
    private PageEndGameTest() {}

    /**
     * Checks that a logout ends a draggable page before vanilla saves the player: the items that the page gives back are
     * in the saved player data.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aLogoutGivesTheItemsBackBeforeTheSave(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new ItemPage(true);
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(player))
                .thenExecute(() -> {
                    GameTestPlayers.logOut(player);
                    page.assertEnded(helper);
                    helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD), COUNT, "emeralds in the inventory");
                    helper.assertValueEqual(PageEndGameTest.savedEmeralds(player), COUNT, "emeralds in the saved player data");
                })
                .thenSucceed();
    }

    /**
     * Checks that the logout that a server stop runs for each connected player, before the players are saved, ends the
     * page in the same way, also a page that refuses.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aServerStopEndsThePage(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new ItemPage(false);
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(player))
                .thenExecute(() -> {
                    Mods.modLoader().onPlayerLogout(player);
                    page.assertEnded(helper);
                    helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD), COUNT, "emeralds in the inventory");
                    helper.assertTrue(AtlantisUI.waitingPage(player) == null, "the page waits after the logout");
                    GameTestPlayers.logOut(player);
                    page.assertEnded(helper);
                })
                .thenSucceed();
    }

    /**
     * Checks that no click of any type on a draggable page, with and without an item on the cursor, makes or loses an
     * item, and that the player has every item after the close. Drags spread the item over two slots.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void clicksOnADraggablePageKeepTheItems(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        player.setGameMode(GameType.SURVIVAL);
        var page = new ItemPage(true);
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(player))
                .thenExecute(() -> {
                    var menu = PageEndGameTest.container(player);
                    for (var slot = 0; slot < menu.slots.size(); slot++) {
                        for (var type : ClickType.values()) {
                            if (type == ClickType.QUICK_CRAFT) {
                                PageEndGameTest.drag(menu, player, slot);
                                continue;
                            }

                            menu.clicked(slot, 0, type, player);
                            menu.clicked(slot, 1, type, player);
                            menu.clicked(slot, Inventory.SLOT_OFFHAND, type, player);
                            var total = player.getInventory().countItem(Items.EMERALD) + menu.atlantisInventory().countItem(Items.EMERALD) + menu.getCarried().getCount() + page.dropped(player);
                            helper.assertValueEqual(total, COUNT, "emeralds after " + type + " on slot " + slot);
                        }
                    }

                    player.doCloseContainer();
                    page.assertEnded(helper);
                    helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD) + page.dropped(player), COUNT, "emeralds after the close");
                })
                .thenSucceed();
    }

    /**
     * Drags the item on the cursor over a slot and the next one with the left mouse button.
     *
     * @param menu the menu
     * @param player the player
     * @param slot the first slot
     */
    private static void drag(AtlantisContainerMenuInternal menu, ServerPlayer player, int slot) {
        menu.clicked(AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT, player);
        menu.clicked(slot, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT, player);
        menu.clicked((slot + 1) % menu.slots.size(), AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT, player);
        menu.clicked(AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX, AbstractContainerMenu.getQuickcraftMask(2, 0), ClickType.QUICK_CRAFT, player);
    }

    /**
     * Checks that a page whose hooks throw stops neither a close nor a logout.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aHookThatThrowsStopsNothing(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new ItemPage(true);
        page.failing = true;
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(player))
                .thenExecute(() -> {
                    player.closeContainer();
                    helper.assertTrue(player.containerMenu == player.inventoryMenu, "the page is still open");
                    page.assertEnded(helper);
                    page.events.clear();
                    AtlantisUI.open(player, page);
                })
                .thenWaitUntil(() -> page.fill(player))
                .thenExecute(() -> {
                    GameTestPlayers.logOut(player);
                    page.assertEnded(helper);
                    helper.assertTrue(player.server.getPlayerList().getPlayer(player.getUUID()) == null, "the player is still online");
                })
                .thenSucceed();
    }

    /**
     * Checks that a death ends a draggable page before the inventory drops, also a page that refuses to close, so that
     * the items that the page gives back drop with the inventory.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aDeathDropsTheItemsOfThePage(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new ItemPage(false);
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(player))
                .thenExecute(() -> {
                    PageEndGameTest.kill(player);
                    page.assertEnded(helper);
                    helper.assertValueEqual(page.dropped(player), COUNT, "dropped emeralds");
                    helper.assertTrue(AtlantisUI.waitingPage(player) == null, "the page waits for the respawn");
                    var respawned = player.server.getPlayerList().respawn(player, false, Entity.RemovalReason.KILLED);
                    page.assertEnded(helper);
                    helper.assertValueEqual(respawned.getInventory().countItem(Items.EMERALD), 0, "emeralds after the respawn");
                    GameTestPlayers.logOut(respawned);
                })
                .thenSucceed();
    }

    /**
     * Checks that a death with {@code keepInventory} leaves the items of the page in the inventory, and that the new
     * entity has them. The question that the page opens at the close does not open for the dead player.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = "atlantis_page_keep_inventory", timeoutTicks = TIMEOUT)
    public static void aDeathWithKeepInventoryKeepsTheItems(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new ItemPage(false);
        page.question = new QuestionPage(true);
        var rule = player.server.getGameRules().getRule(GameRules.RULE_KEEPINVENTORY);
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(player))
                .thenExecute(() -> {
                    rule.set(true, player.server);
                    PageEndGameTest.kill(player);
                    rule.set(false, player.server);
                    page.assertEnded(helper);
                    helper.assertValueEqual(page.dropped(player), 0, "dropped emeralds");
                    helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD), COUNT, "emeralds of the dead player");
                })
                .thenWaitUntil(() -> helper.assertTrue(page.question.built, "the question is not built"))
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> {
                    helper.assertTrue(AtlantisUI.openPage(player) == null, "the question opened for a dead player");
                    rule.set(true, player.server);
                    var respawned = player.server.getPlayerList().respawn(player, false, Entity.RemovalReason.KILLED);
                    rule.set(false, player.server);
                    helper.assertValueEqual(respawned.getInventory().countItem(Items.EMERALD), COUNT, "emeralds of the new entity");
                })
                .thenSucceed();
    }

    /**
     * Checks that the end credits end a page that refuses, before the player leaves the level, and that the new entity
     * has the items.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void theEndCreditsEndThePage(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new ItemPage(false);
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(player))
                .thenExecute(() -> {
                    player.showEndCredits();
                    page.assertEnded(helper);
                    helper.assertTrue(AtlantisUI.waitingPage(player) == null, "the page waits during the credits");
                    var respawned = player.server.getPlayerList().respawn(player, true, Entity.RemovalReason.CHANGED_DIMENSION);
                    helper.assertValueEqual(respawned.getInventory().countItem(Items.EMERALD), COUNT, "emeralds of the new entity");
                })
                .thenSucceed();
    }

    /**
     * Checks that a second login of the account into the level of the first entity ends the page of the first entity, also
     * a page that refuses.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aSecondLoginInTheSameLevelEndsThePage(GameTestHelper helper) {
        PageEndGameTest.logsInTwice(helper, helper.getLevel());
    }

    /**
     * Checks that a second login of the account while the first entity is in another level, where vanilla does not remove
     * it, ends the page of the first entity, also a page that refuses.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aSecondLoginFromAnotherLevelEndsThePage(GameTestHelper helper) {
        PageEndGameTest.logsInTwice(helper, helper.getLevel().getServer().getLevel(Level.NETHER));
    }

    /**
     * Checks that a second login of the account ends a refused page of the first entity that waits behind its question,
     * and that the items go to the first entity.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aSecondLoginEndsAWaitingPage(GameTestHelper helper) {
        var profile = new GameProfile(UUID.randomUUID(), "test-second-login");
        var first = GameTestPlayers.mock(helper, profile);
        var question = new QuestionPage(true);
        var page = new ItemPage(false);
        page.question = question;
        AtlantisUI.open(first, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(first))
                .thenExecute(first::doCloseContainer)
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, first, question))
                .thenExecute(() -> {
                    var second = GameTestPlayers.mock(helper, profile);
                    page.assertEnded(helper);
                    helper.assertValueEqual(first.getInventory().countItem(Items.EMERALD), COUNT, "emeralds of the first entity");
                    helper.assertValueEqual(second.getInventory().countItem(Items.EMERALD), 0, "emeralds of the second entity");
                    GameTestPlayers.logOut(first);
                    GameTestPlayers.logOut(second);
                })
                .thenSucceed();
    }

    /**
     * Logs an account in a second time while its first entity is in the level with an open page, as when two logins finish
     * the configuration at the same time, and checks that the page gives its items to the first entity.
     *
     * @param helper the GameTest helper
     * @param level the level of the first entity
     */
    private static void logsInTwice(GameTestHelper helper, ServerLevel level) {
        var profile = new GameProfile(UUID.randomUUID(), "test-second-login");
        var first = GameTestPlayers.mock(helper, profile);
        if (first.serverLevel() != level) {
            first.teleportTo(level, 0, 100, 0, 0, 0);
            helper.assertTrue(first.serverLevel() == level, "the first entity did not change its level");
        }

        var page = new ItemPage(false);
        AtlantisUI.open(first, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(first))
                .thenExecute(() -> {
                    var second = GameTestPlayers.mock(helper, profile);
                    page.assertEnded(helper);
                    helper.assertValueEqual(first.getInventory().countItem(Items.EMERALD), COUNT, "emeralds of the first entity");
                    helper.assertValueEqual(second.getInventory().countItem(Items.EMERALD), 0, "emeralds of the second entity");
                    helper.assertTrue(AtlantisUI.waitingPage(second) == null, "the page waits for the second entity");
                    GameTestPlayers.logOut(first);
                    GameTestPlayers.logOut(second);
                })
                .thenSucceed();
    }

    /**
     * Checks that a sync button of a question can drop the refused page, and that the parent that the refused page then
     * opens shows.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aPageDroppedByASyncButtonOpensItsParent(GameTestHelper helper) {
        PageEndGameTest.opensTheParent(helper, false);
    }

    /**
     * Checks that an async button of a question can drop the refused page, and that the parent that the refused page then
     * opens shows.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aPageDroppedByAnAsyncButtonOpensItsParent(GameTestHelper helper) {
        PageEndGameTest.opensTheParent(helper, true);
    }

    /**
     * Closes a page that refuses and opens a question, clicks the button of the question that closes it, and checks that
     * the question closes once with its hooks, that the refused page ends, and that its parent opens.
     *
     * @param helper the GameTest helper
     * @param async {@code true} for an async button
     */
    private static void opensTheParent(GameTestHelper helper, boolean async) {
        var player = GameTestPlayers.mock(helper);
        var parent = new QuestionPage(true);
        var question = new QuestionPage(true);
        question.async = async;
        var page = new ItemPage(false);
        page.question = question;
        page.parent = parent;
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(player))
                .thenExecute(player::doCloseContainer)
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, question))
                .thenWaitUntil(() -> helper.assertFalse(AtlantisUI.LOCKED.contains(player.getUUID()), "player is locked"))
                .thenExecute(() -> PageEndGameTest.container(player).clicked(0, 0, ClickType.PICKUP, player))
                .thenWaitUntil(() -> page.assertEnded(helper))
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, parent))
                .thenExecute(() -> helper.assertValueEqual(question.closes.get(), 1, "closes of the question"))
                .thenSucceed();
    }

    /**
     * Checks that a page without items that refuses to close stays open at the death, and opens again after the respawn
     * for the new entity.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aRefusedPageComesBackAfterTheRespawn(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new QuestionPage(false);
        var respawned = new AtomicReference<ServerPlayer>();
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, page))
                .thenExecute(() -> PageEndGameTest.kill(player))
                .thenIdle(5)
                .thenExecute(() -> {
                    PageEndGameTest.shows(helper, player, page);
                    helper.assertTrue(AtlantisUI.waitingPage(player) == null, "the page closed at the death");
                    respawned.set(player.server.getPlayerList().respawn(player, false, Entity.RemovalReason.KILLED));
                })
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, respawned.get(), page))
                .thenSucceed();
    }

    /**
     * Checks that a living player who gets a new entity, as after the End, has the items of the page in the new
     * inventory.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aRespawnGivesTheItemsToTheNewEntity(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new ItemPage(true);
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(player))
                .thenExecute(() -> {
                    var respawned = player.server.getPlayerList().respawn(player, true, Entity.RemovalReason.CHANGED_DIMENSION);
                    page.assertEnded(helper);
                    helper.assertValueEqual(respawned.getInventory().countItem(Items.EMERALD), COUNT, "emeralds of the new entity");
                })
                .thenSucceed();
    }

    /**
     * Checks that a refused page ends when a close drops it while its question is open.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aCloseEndsTheRefusedPage(GameTestHelper helper) {
        PageEndGameTest.dropsTheRefusedPage(helper, new QuestionPage(true), AtlantisUI::close);
    }

    /**
     * Checks that a refused page ends when a filter drops it.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aDropEndsTheRefusedPage(GameTestHelper helper) {
        PageEndGameTest.dropsTheRefusedPage(helper, new QuestionPage(true), player -> AtlantisUI.dropWaiting(player, page -> true));
    }

    /**
     * Checks that a refused page ends when another page waits in its place.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anotherWaitingPageEndsTheRefusedPage(GameTestHelper helper) {
        PageEndGameTest.dropsTheRefusedPage(helper, new QuestionPage(true), player -> AtlantisUI.open(player, new QuestionPage(true), true));
    }

    /**
     * Checks that a refused page ends when its question refuses to close too.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aQuestionThatRefusesEndsTheRefusedPage(GameTestHelper helper) {
        PageEndGameTest.dropsTheRefusedPage(helper, new QuestionPage(false), ServerPlayer::doCloseContainer);
    }

    /**
     * Checks that a refused page ends at a logout while its question is open.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aLogoutEndsTheRefusedPage(GameTestHelper helper) {
        PageEndGameTest.dropsTheRefusedPage(helper, new QuestionPage(true), GameTestPlayers::logOut);
    }

    /**
     * Checks that a question that a refused page opens shows, also when its build takes longer than a tick, and that the
     * refused page comes back with its items when the player closes the question.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aSlowQuestionShowsBeforeTheRefusedPage(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var question = new QuestionPage(true);
        question.holdTheBuild(helper);
        var page = new ItemPage(false);
        page.question = question;
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(player))
                .thenExecute(player::doCloseContainer)
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertTrue(player.containerMenu == player.inventoryMenu, "the refused page opened before its question");
                    question.build.countDown();
                })
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, question))
                .thenExecute(player::doCloseContainer)
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, page))
                .thenExecute(() -> {
                    helper.assertValueEqual(PageEndGameTest.container(player).atlantisInventory().countItem(Items.EMERALD), COUNT, "emeralds in the page");
                    helper.assertTrue(page.events.equals(List.of("onClose")), "hooks of the refused page: " + page.events);
                })
                .thenSucceed();
    }

    /**
     * Checks that a page that opens with an old player entity opens for the new one, and that an editor page comes back
     * after an answer that the player gives after a respawn.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aLateOpenUsesTheNewEntity(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var editor = new EmptyEditor();
        var plain = new QuestionPage(true);
        var respawned = new AtomicReference<ServerPlayer>();
        AtlantisUI.open(player, editor);

        helper.startSequence()
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, editor))
                .thenExecute(() -> editor.ask(PlayerReference.get(player), ChatPrompt.builder().build(), answer -> {}))
                .thenWaitUntil(() -> helper.assertTrue(player.containerMenu == player.inventoryMenu, "the editor did not close"))
                .thenExecute(() -> {
                    respawned.set(player.server.getPlayerList().respawn(player, true, Entity.RemovalReason.CHANGED_DIMENSION));
                    helper.assertTrue(ChatPrompt.answer(player.getUUID(), "answer"), "no prompt waits");
                })
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, respawned.get(), editor))
                .thenExecute(() -> AtlantisUI.open(player, plain))
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, respawned.get(), plain))
                .thenExecute(() -> helper.assertTrue(player.containerMenu == player.inventoryMenu, "the old entity has a page"))
                .thenSucceed();
    }

    /**
     * Checks that a teardown drops a page that waits, if the addon opened it, also if the class of the page belongs to
     * Atlantis.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aTeardownDropsAWaitingPage(GameTestHelper helper) {
        var addon = "atlantis_waiting_page_test";
        var player = GameTestPlayers.mock(helper);
        var page = AtlantisUI.createPage(PageOptions.builder().rows(1).build());

        AddonOwnership.runAs(addon, () -> {
            AtlantisUI.open(player, page, true);
        });
        helper.assertValueEqual(AtlantisUI.countOwnedBy(addon), 1, "pages of the addon");
        helper.assertValueEqual(AtlantisUI.closeOwnedBy(addon), 1, "dropped pages");
        helper.assertTrue(AtlantisUI.waitingPage(player) == null, "the page still waits");
        helper.succeed();
    }

    /**
     * Checks that a teardown drops a page that is built now, if the addon opened it, and that the addon can open the page
     * again after that.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aTeardownDropsAPageInItsBuild(GameTestHelper helper) {
        var addon = "atlantis_built_page_test";
        var player = GameTestPlayers.mock(helper);
        var page = new QuestionPage(true);
        page.holdTheBuild(helper);

        AddonOwnership.runAs(addon, () -> {
            AtlantisUI.open(player, page);
        });
        AtlantisUI.closeOwnedBy(addon);
        page.build.countDown();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(page.built, "the page is not built"))
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> helper.assertTrue(AtlantisUI.openPage(player) == null, "the page opened after the teardown"))
                .thenExecute(() -> AddonOwnership.runAs(addon, () -> {
                    AtlantisUI.open(player, page);
                }))
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, page))
                .thenSucceed();
    }

    /**
     * Checks that a close packet for a page that another page replaced leaves the new page open.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aCloseOfTheReplacedPageIsIgnored(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var first = new QuestionPage(true);
        var second = new QuestionPage(true);
        var id = new AtomicInteger();
        AtlantisUI.open(player, first);

        helper.startSequence()
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, first))
                .thenExecute(() -> {
                    id.set(player.containerMenu.containerId);
                    AtlantisUI.open(player, second);
                })
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, second))
                .thenExecute(() -> {
                    player.connection.handleContainerClose(new ServerboundContainerClosePacket(id.get()));
                    PageEndGameTest.shows(helper, player, second);
                    player.connection.handleContainerClose(new ServerboundContainerClosePacket(player.containerMenu.containerId));
                    helper.assertTrue(player.containerMenu == player.inventoryMenu, "the page did not close");
                })
                .thenSucceed();
    }

    /**
     * Checks that a close packet that the client sent before it got the same page with new contents closes the page, and
     * that the client gets a close packet for the new menu.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aCloseThatCrossesARefreshCloses(GameTestHelper helper) {
        PageEndGameTest.closesAcrossAnUpdate(helper, AtlantisUI::refresh);
    }

    /**
     * Checks the same for an update that shows a new object of the page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aCloseThatCrossesAnUpdateCloses(GameTestHelper helper) {
        PageEndGameTest.closesAcrossAnUpdate(helper, (player, page) -> AtlantisUI.update(player, new QuestionPage(true)));
    }

    /**
     * Opens a page, shows it again with new contents, and sends the close packet for the first menu.
     *
     * @param helper the GameTest helper
     * @param update shows the page again
     */
    private static void closesAcrossAnUpdate(GameTestHelper helper, BiConsumer<ServerPlayer, Page> update) {
        var player = GameTestPlayers.mock(helper);
        var page = new QuestionPage(true);
        var old = new AtomicInteger();
        var next = new AtomicInteger();
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, page))
                .thenExecute(() -> {
                    old.set(player.containerMenu.containerId);
                    update.accept(player, page);
                })
                .thenWaitUntil(() -> helper.assertFalse(PageEndGameTest.container(player).containerId == old.get(), "the page did not refresh"))
                .thenExecute(() -> {
                    next.set(player.containerMenu.containerId);
                    GameTestConnections.sent(player);
                    player.connection.handleContainerClose(new ServerboundContainerClosePacket(old.get()));
                    helper.assertTrue(player.containerMenu == player.inventoryMenu, "the page is still open");
                })
                .thenIdle(1)
                .thenExecute(() -> helper.assertTrue(GameTestConnections.sent(player).stream().anyMatch(packet -> packet instanceof ClientboundContainerClosePacket close && close.getContainerId() == next.get()), "no close packet for the new menu"))
                .thenSucceed();
    }

    /**
     * Checks that a refresh whose page closed during its build does not end the prompt that was asked in the meantime,
     * and that a page that opens ends it.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aBuildThatNeverShowsKeepsThePrompt(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new QuestionPage(true);
        var ends = new ArrayList<ChatPrompt.EndReason>();
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, page))
                .thenExecute(() -> {
                    page.holdTheBuild(helper);
                    helper.assertTrue(AtlantisUI.refresh(player, page), "the page does not refresh");
                    AtlantisUI.close(player);
                    ChatPrompt.builder().timeout(null).build().ask(player, answer -> {}, ends::add);
                    page.build.countDown();
                })
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> {
                    helper.assertTrue(ends.isEmpty(), "the prompt ended: " + ends);
                    helper.assertTrue(ChatPrompt.isWaiting(player.getUUID()), "no prompt waits");
                    AtlantisUI.open(player, page);
                })
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, page))
                .thenExecute(() -> helper.assertTrue(ends.equals(List.of(ChatPrompt.EndReason.PAGE_OPENED)), "ends of the prompt: " + ends))
                .thenSucceed();
    }

    /**
     * Fills a page that refuses to close, closes it, waits for its question, drops the refused page, and checks that it
     * ended once with its items.
     *
     * @param helper the GameTest helper
     * @param question the page that the refused page opens
     * @param drop drops the refused page
     */
    private static void dropsTheRefusedPage(GameTestHelper helper, QuestionPage question, Consumer<ServerPlayer> drop) {
        var player = GameTestPlayers.mock(helper);
        var page = new ItemPage(false);
        page.question = question;
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> page.fill(player))
                .thenExecute(player::doCloseContainer)
                .thenWaitUntil(() -> PageEndGameTest.shows(helper, player, question))
                .thenExecute(() -> {
                    helper.assertTrue(AtlantisUI.waitingPage(player) == page, "the refused page does not wait");
                    drop.accept(player);
                })
                .thenWaitUntil(() -> page.assertEnded(helper))
                .thenExecute(() -> helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD), COUNT, "emeralds in the inventory"))
                .thenIdle(5)
                .thenExecute(() -> page.assertEnded(helper))
                .thenSucceed();
    }

    /**
     * Kills the player as damage does.
     *
     * @param player the player
     */
    private static void kill(ServerPlayer player) {
        player.setHealth(0);
        player.die(player.damageSources().generic());
    }

    /**
     * Counts the emeralds in the inventory of the saved player data.
     *
     * @param player the player
     * @return the number of emeralds
     */
    private static int savedEmeralds(ServerPlayer player) {
        try {
            var file = player.server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(player.getUUID() + ".dat");
            var items = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()).getList("Inventory", 10);
            var count = 0;
            for (var index = 0; index < items.size(); index++) {
                var item = items.getCompound(index);
                count += item.getString("id").equals("minecraft:emerald") ? item.getInt("count") : 0;
            }

            return count;
        } catch (IOException e) {
            throw new GameTestAssertException("The player data cannot be read: " + e);
        }
    }

    /**
     * Fails the test if the player does not see the page.
     *
     * @param helper the GameTest helper
     * @param player the player
     * @param page the page
     */
    private static void shows(GameTestHelper helper, ServerPlayer player, Page page) {
        helper.assertTrue(PageEndGameTest.container(player).atlantisInventory().page() == page, "another page is open");
    }

    /**
     * Gets the open container.
     *
     * @param player the player
     * @return the container
     */
    private static AtlantisContainerMenuInternal container(ServerPlayer player) {
        var container = AtlantisUI.currentContainer(player);
        if (container == null) {
            throw new GameTestAssertException("no page is open");
        }
        return container;
    }

    /**
     * A draggable page that records its close hooks and gives its items back at the last change.
     */
    private static final class ItemPage implements Page {

        private final List<String> events = new ArrayList<>();
        private final String mark = UUID.randomUUID().toString();
        private final boolean closes;
        private @Nullable QuestionPage question;
        private @Nullable QuestionPage parent;
        private boolean failing;

        /**
         * Creates the page.
         *
         * @param closes {@code false} if the page refuses to close
         */
        private ItemPage(boolean closes) {
            this.closes = closes;
        }

        /**
         * Puts marked emeralds in the open page.
         *
         * @param player the player who has the page open
         */
        private void fill(ServerPlayer player) {
            var inventory = PageEndGameTest.container(player).atlantisInventory();
            if (inventory.page() != this) {
                throw new GameTestAssertException("another page is open");
            }

            var stack = new ItemStack(Items.EMERALD, COUNT);
            stack.set(DataComponents.CUSTOM_NAME, Component.literal(this.mark));
            inventory.setItem(0, stack);
        }

        /**
         * Counts the marked emeralds that lie in the level of the player.
         *
         * @param player the player
         * @return the number of emeralds
         */
        private int dropped(ServerPlayer player) {
            return player.serverLevel().getEntities(EntityTypeTest.forClass(ItemEntity.class), entity -> {
                var name = entity.getItem().get(DataComponents.CUSTOM_NAME);
                return name != null && this.mark.equals(name.getString());
            }).stream().mapToInt(entity -> entity.getItem().getCount()).sum();
        }

        /**
         * Fails the test unless each close hook ran once, in order, with a valid player entity.
         *
         * @param helper the GameTest helper
         */
        private void assertEnded(GameTestHelper helper) {
            helper.assertTrue(this.events.equals(ENDED), "close hooks: " + this.events);
        }

        /**
         * Records a hook, and throws if the page is failing.
         *
         * @param hook the name of the hook
         * @param player the player that the hook got
         */
        private void record(String hook, PlayerReference player) {
            this.events.add(player.entity() == null ? hook + " without an entity" : hook);
            if (this.failing) {
                throw new IllegalStateException("The test page fails in " + hook);
            }
        }

        /**
         * Gets the options of the page.
         *
         * @param player the player who sees the page
         * @return the options
         */
        @Override
        public PageOptions options(PlayerReference player) {
            return PageOptions.builder().rows(1).draggable(true).build();
        }

        /**
         * Records the close.
         *
         * @param player the player who closes the page
         * @return {@code true} if the page closes
         */
        @Override
        public boolean onClose(PlayerReference player) {
            this.record("onClose", player);
            if (this.question != null) {
                AtlantisUI.open(player, this.question);
            }
            return this.closes;
        }

        /**
         * Records the end of the page, and opens the parent page if there is one.
         *
         * @param player the player who saw the page
         */
        @Override
        public void afterClose(PlayerReference player) {
            this.record("afterClose", player);
            if (this.parent != null) {
                AtlantisUI.open(player, this.parent);
            }
        }

        /**
         * Records the last change, and gives the items of the page back to the player.
         *
         * @param player the player who sees the page
         * @param inventory the inventory of the page
         * @param closed {@code true} for the last change
         */
        @Override
        public void onChanged(PlayerReference player, AtlantisInventoryInternal inventory, boolean closed) {
            if (!closed) {
                return;
            }

            this.record("onChanged", player);
            var entity = player.entity();
            if (entity != null) {
                for (var slot = 0; slot < inventory.getContainerSize(); slot++) {
                    entity.getInventory().placeItemBackInInventory(inventory.removeItemNoUpdate(slot));
                }
            }
        }
    }

    /**
     * A page with one row and no items.
     */
    private static final class QuestionPage implements Page {

        private final boolean accepts;
        private final AtomicInteger closes = new AtomicInteger();
        private boolean async;
        private volatile @Nullable CountDownLatch build;
        private volatile boolean built;

        /**
         * Creates the page.
         *
         * @param accepts {@code false} if the page refuses to close
         */
        private QuestionPage(boolean accepts) {
            this.accepts = accepts;
        }

        /**
         * Makes the next build of the page wait until the test opens the latch or ends.
         *
         * @param helper the GameTest helper
         */
        private void holdTheBuild(GameTestHelper helper) {
            var latch = new CountDownLatch(1);
            this.build = latch;
            GameTestWaits.atTheEnd(helper, latch::countDown);
        }

        /**
         * Gets the options of the page.
         *
         * @param player the player who sees the page
         * @return the options
         */
        @Override
        public PageOptions options(PlayerReference player) {
            return PageOptions.builder().rows(1).build();
        }

        /**
         * Adds the buttons of the page.
         *
         * @param player the player who sees the page
         * @param buttons the collector that receives the buttons
         */
        @Override
        public void addButtons(PlayerReference player, ButtonCollector buttons) {
            var latch = this.build;
            if (latch != null) {
                try {
                    latch.await(10, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }

            buttons.collect(Button.builder().item(Items.STONE).index(0).doIf(!this.async, Button.Builder::sync).onClick(Click::closePage));
            this.built = true;
        }

        /**
         * Records the close.
         *
         * @param player the player who closes the page
         * @return {@code true} if the page closes
         */
        @Override
        public boolean onClose(PlayerReference player) {
            this.closes.incrementAndGet();
            return this.accepts;
        }
    }

    /**
     * An editor page without buttons of its own.
     */
    private static final class EmptyEditor extends EditorPage {

        /**
         * Creates the page without a parent.
         */
        private EmptyEditor() {
            super("Empty", null);
        }

        /**
         * Adds the buttons of the page.
         *
         * @param player the player who sees the page
         * @param buttons the collector that receives the buttons
         */
        @Override
        protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {}
    }
}
