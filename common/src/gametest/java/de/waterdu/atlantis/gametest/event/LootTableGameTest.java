package de.waterdu.atlantis.gametest.event;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.item.LootTableEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.NestedLootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Tests the {@link UEvent#LOOT_TABLE_PRE} and {@link UEvent#LOOT_TABLE_POST} events with the dirt block loot table.
 */
public final class LootTableGameTest {

    /**
     * Prevents instantiation.
     */
    private LootTableGameTest() {}

    /**
     * Checks that the loot table drops dirt when no listener changes it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void rollsNormallyWithoutListeners(GameTestHelper helper) {
        var drops = roll(helper, origin(helper));

        assertDrops(helper, drops, Items.DIRT);
        helper.succeed();
    }

    /**
     * Checks that the loot table drops nothing when a listener cancels the pre event.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void cancellingPreDropsNothing(GameTestHelper helper) {
        var origin = origin(helper);
        listenPre(origin, LootTableEventPayload::cancel);

        assertDrops(helper, roll(helper, origin));
        helper.succeed();
    }

    /**
     * Checks that drops that a pre listener overrides replace the normal drops.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void preCanOverrideDrops(GameTestHelper helper) {
        var origin = origin(helper);
        listenPre(origin, payload -> payload.overrideDrops(new ItemStack(Items.DIAMOND)));

        assertDrops(helper, roll(helper, origin), Items.DIAMOND);
        helper.succeed();
    }

    /**
     * Checks that drops that a pre listener adds come before the normal drops.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void preCanAddDrops(GameTestHelper helper) {
        var origin = origin(helper);
        listenPre(origin, payload -> payload.addDrops(new ItemStack(Items.EMERALD)));

        assertDrops(helper, roll(helper, origin), Items.EMERALD, Items.DIRT);
        helper.succeed();
    }

    /**
     * Checks that drops of a pre and a post listener with more items than a stack can have are split into stacks, on both
     * loaders.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void addedDropsAreSplitIntoStacks(GameTestHelper helper) {
        var origin = origin(helper);
        listenPre(origin, payload -> payload.addDrops(new ItemStack(Items.DIAMOND, 128)));
        listenPost(origin, payload -> payload.addDrops(new ItemStack(Items.DIAMOND_SWORD, 2)));

        var drops = roll(helper, origin);

        assertDrops(helper, drops, Items.DIAMOND, Items.DIAMOND, Items.DIRT, Items.DIAMOND_SWORD, Items.DIAMOND_SWORD);
        helper.assertValueEqual(drops.stream().map(ItemStack::getCount).toList(), List.of(64, 64, 1, 1, 1), "counts");
        helper.succeed();
    }

    /**
     * Checks that the loot table drops nothing when a listener cancels the post event.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void cancellingPostDropsNothing(GameTestHelper helper) {
        var origin = origin(helper);
        listenPost(origin, LootTableEventPayload::cancel);

        assertDrops(helper, roll(helper, origin));
        helper.succeed();
    }

    /**
     * Checks that drops that a post listener overrides replace the rolled drops, with their count.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void postCanReplaceDrops(GameTestHelper helper) {
        var origin = origin(helper);
        listenPost(origin, payload -> payload.overrideDrops(new ItemStack(Items.GOLD_INGOT, 2)));

        var drops = roll(helper, origin);

        assertDrops(helper, drops, Items.GOLD_INGOT);
        helper.assertValueEqual(drops.getFirst().getCount(), 2, "count");
        helper.succeed();
    }

    /**
     * Checks that a post listener gets the drops that the loot table rolled.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void postSeesTheRolledDrops(GameTestHelper helper) {
        var origin = origin(helper);
        var seen = new java.util.ArrayList<ItemStack>();
        listenPost(origin, payload -> seen.addAll(payload.drops()));

        roll(helper, origin);

        assertDrops(helper, seen, Items.DIRT);
        helper.succeed();
    }

    /**
     * Checks that a roll through the consumer overload, which mob drops use, fires both events once.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void theConsumerOverloadFiresBothEvents(GameTestHelper helper) {
        var origin = origin(helper);
        var pre = new AtomicInteger();
        var post = new AtomicInteger();
        listenPre(origin, payload -> pre.incrementAndGet());
        listenPost(origin, payload -> post.incrementAndGet());
        var drops = new ArrayList<ItemStack>();

        table(helper).getRandomItems(params(helper, origin), 0L, drops::add);

        assertDrops(helper, drops, Items.DIRT);
        helper.assertValueEqual(pre.get(), 1, "pre count");
        helper.assertValueEqual(post.get(), 1, "post count");
        helper.succeed();
    }

    /**
     * Checks that a table that rolls another table fires the events once, for the outer table.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aNestedTableFiresTheEventsOnce(GameTestHelper helper) {
        var origin = origin(helper);
        var pre = new AtomicInteger();
        var post = new AtomicInteger();
        listenPre(origin, payload -> pre.incrementAndGet());
        listenPost(origin, payload -> post.incrementAndGet());
        var outer = LootTable.lootTable()
                .withPool(LootPool.lootPool().add(NestedLootTable.lootTableReference(Blocks.DIRT.getLootTable())))
                .build();

        var drops = outer.getRandomItems(params(helper, origin));

        assertDrops(helper, drops, Items.DIRT);
        helper.assertValueEqual(pre.get(), 1, "pre count");
        helper.assertValueEqual(post.get(), 1, "post count");
        helper.succeed();
    }

    /**
     * Gets the loot origin of the test. Each test has its own structure, so the listeners see only their own rolls.
     *
     * @param helper the helper of the running test
     * @return the absolute position of the origin
     */
    private static Vec3 origin(GameTestHelper helper) {
        return helper.absoluteVec(new Vec3(1.5, 2, 1.5));
    }

    /**
     * Rolls the dirt block loot table at the origin, with an empty tool.
     *
     * @param helper the helper of the running test
     * @param origin the origin of the loot
     * @return the drops
     */
    private static List<ItemStack> roll(GameTestHelper helper, Vec3 origin) {
        return table(helper).getRandomItems(params(helper, origin));
    }

    /**
     * @param helper the helper of the running test
     * @return the dirt block loot table
     */
    private static LootTable table(GameTestHelper helper) {
        return helper.getLevel().getServer().reloadableRegistries().getLootTable(Blocks.DIRT.getLootTable());
    }

    /**
     * Creates the block loot parameters at the origin, with an empty tool.
     *
     * @param helper the helper of the running test
     * @param origin the origin of the loot
     * @return the parameters
     */
    private static LootParams params(GameTestHelper helper, Vec3 origin) {
        return new LootParams.Builder(helper.getLevel())
                .withParameter(LootContextParams.ORIGIN, origin)
                .withParameter(LootContextParams.TOOL, ItemStack.EMPTY)
                .withParameter(LootContextParams.BLOCK_STATE, Blocks.DIRT.defaultBlockState())
                .create(LootContextParamSets.BLOCK);
    }

    /**
     * Checks that the items of the drops are the expected items, in the same order.
     *
     * @param helper the helper of the running test
     * @param drops the drops to check
     * @param expected the expected items
     */
    private static void assertDrops(GameTestHelper helper, List<ItemStack> drops, net.minecraft.world.item.Item... expected) {
        helper.assertValueEqual(drops.stream().map(ItemStack::getItem).toList(), List.of(expected), "drops");
    }

    /**
     * Listens for {@link UEvent#LOOT_TABLE_PRE} and gives the payloads with the given origin to the listener.
     *
     * @param origin the origin to listen for
     * @param listener receives each payload with the origin
     */
    private static void listenPre(Vec3 origin, Consumer<LootTableEventPayload.Pre> listener) {
        Mods.modLoader().event(UEvent.LOOT_TABLE_PRE).listen(payload -> {
            if (origin.equals(payload.parameter(LootContextParams.ORIGIN))) {
                listener.accept(payload);
            }
            return InteractionResult.PASS;
        });
    }

    /**
     * Listens for {@link UEvent#LOOT_TABLE_POST} and gives the payloads with the given origin to the listener.
     *
     * @param origin the origin to listen for
     * @param listener receives each payload with the origin
     */
    private static void listenPost(Vec3 origin, Consumer<LootTableEventPayload.Post> listener) {
        Mods.modLoader().event(UEvent.LOOT_TABLE_POST).listen(payload -> {
            if (origin.equals(payload.parameter(LootContextParams.ORIGIN))) {
                listener.accept(payload);
            }
            return InteractionResult.PASS;
        });
    }
}
