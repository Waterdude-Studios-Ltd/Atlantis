package de.waterdu.atlantis.gametest.neoforge;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.util.item.BlockUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.BlockEvent;

/**
 * Block changes of {@link BlockUtils} against the NeoForge block events.
 */
public final class NeoForgeBlockGameTest {

    private static final BlockPos INSIDE = new BlockPos(2, 2, 2);

    /**
     * Prevents instantiation.
     */
    private NeoForgeBlockGameTest() {}

    /**
     * Checks that a {@link BlockEvent.BreakEvent} listener can stop {@link BlockUtils#removeBlock}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = "atlantis_neoforge_blocks")
    public static void aBlockBreakListenerCanStopRemoveBlock(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        helper.setBlock(INSIDE, Blocks.DIRT);
        var pos = helper.absolutePos(INSIDE);
        NeoForge.EVENT_BUS.addListener(BlockEvent.BreakEvent.class, event -> {
            if (event.getPos().equals(pos)) {
                event.setCanceled(true);
            }
        });

        var removed = BlockUtils.removeBlock(player, pos);

        helper.assertFalse(removed, "removeBlock ignored the cancellation");
        helper.assertBlockPresent(Blocks.DIRT, INSIDE);
        helper.succeed();
    }
}
