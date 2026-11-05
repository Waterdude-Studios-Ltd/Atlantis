package de.waterdu.atlantis.gametest.fabric;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.util.item.BlockUtils;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;

/**
 * Block changes of {@link BlockUtils} against the Fabric block events.
 */
public final class FabricBlockGameTest {

    private static final BlockPos INSIDE = new BlockPos(2, 2, 2);

    /**
     * Prevents instantiation.
     */
    private FabricBlockGameTest() {}

    /**
     * Checks that a {@link PlayerBlockBreakEvents#BEFORE} listener can stop {@link BlockUtils#removeBlock}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = "atlantis_fabric_blocks")
    public static void aBlockBreakListenerCanStopRemoveBlock(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        helper.setBlock(INSIDE, Blocks.DIRT);
        var pos = helper.absolutePos(INSIDE);
        PlayerBlockBreakEvents.BEFORE.register((level, breaker, at, state, blockEntity) -> !at.equals(pos));

        var removed = BlockUtils.removeBlock(player, pos);

        helper.assertFalse(removed, "removeBlock ignored the cancellation");
        helper.assertBlockPresent(Blocks.DIRT, INSIDE);
        helper.succeed();
    }
}
