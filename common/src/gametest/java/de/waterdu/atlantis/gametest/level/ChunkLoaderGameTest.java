package de.waterdu.atlantis.gametest.level;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.level.chunk.AtlantisChunk;
import de.waterdu.atlantis.level.chunk.AtlantisChunkLoader;
import de.waterdu.atlantis.level.chunk.AtlantisChunkStorage;
import de.waterdu.atlantis.util.level.ConfigurableLevel;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.ChunkPos;

/**
 * Tests chunk forcing through AtlantisChunkLoader, which uses tickets of Atlantis. Each test uses its own chunks, far from the test structures.
 */
public final class ChunkLoaderGameTest {

    private static final String BATCH = "atlantis_chunks";
    private static final String SETUP_BATCH = "atlantis_chunks_setup";
    private static final int BASE = 2000;
    private static final int TICKET_UPDATE_DELAY = 2;

    /**
     * Prevents instantiation.
     */
    private ChunkLoaderGameTest() {}

    /**
     * Checks that loading a chunk forces it and stores it as a transient chunk only.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void loadForcesATransientChunk(GameTestHelper helper) {
        var chunk = chunk(helper, 0, 0);

        AtlantisChunkLoader.load(chunk);

        afterTicketUpdate(helper, () -> {
            assertForced(helper, chunk.pos(), true);
            helper.assertTrue(storage().transientChunks().contains(chunk), "chunk not stored as transient");
            helper.assertFalse(storage().permanentChunks().contains(chunk), "chunk stored as permanent");
        }, () -> AtlantisChunkLoader.unload(chunk));
    }

    /**
     * Checks that loading a permanent chunk forces it and stores it as a permanent chunk only.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void loadForcesAPermanentChunk(GameTestHelper helper) {
        var chunk = chunk(helper, 1, 0);

        AtlantisChunkLoader.load(chunk, true);

        afterTicketUpdate(helper, () -> {
            assertForced(helper, chunk.pos(), true);
            helper.assertTrue(storage().permanentChunks().contains(chunk), "chunk not stored as permanent");
            helper.assertFalse(storage().transientChunks().contains(chunk), "chunk stored as transient");
        }, () -> AtlantisChunkLoader.unload(chunk));
    }

    /**
     * Checks that unloading a chunk stops forcing it and removes it from the storage.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void unloadReleasesAndForgetsTheChunk(GameTestHelper helper) {
        var chunk = chunk(helper, 2, 0);
        AtlantisChunkLoader.load(chunk, true);

        AtlantisChunkLoader.unload(chunk);

        afterTicketUpdate(helper, () -> {
            assertForced(helper, chunk.pos(), false);
            helper.assertFalse(storage().permanentChunks().contains(chunk), "chunk still stored");
        }, () -> {});
    }

    /**
     * Checks that unloading a chunk of Atlantis keeps the chunk loaded when {@code /forceload} also forces it, and
     * that the vanilla force flag stays.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void unloadKeepsAVanillaForcedChunkForced(GameTestHelper helper) {
        var chunk = chunk(helper, 9, 0);
        var level = helper.getLevel();
        level.setChunkForced(chunk.x(), chunk.z(), true);
        AtlantisChunkLoader.load(chunk, true);

        AtlantisChunkLoader.unload(chunk);

        afterTicketUpdate(helper, () -> {
            assertForced(helper, chunk.pos(), false);
            helper.assertTrue(level.getForcedChunks().contains(chunk.pos().toLong()), "vanilla force flag was cleared");
            helper.assertTrue(tickets(helper, chunk.pos()).contains("Ticket[forced "), "vanilla ticket was removed");
        }, () -> level.setChunkForced(chunk.x(), chunk.z(), false));
    }

    /**
     * Checks that two owners can force the same chunk, and that the chunk stays forced for one owner when the other
     * owner unloads it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void anOwnerKeepsTheChunkWhenAnotherOwnerUnloadsIt(GameTestHelper helper) {
        var first = new AtlantisChunk("atlantis_test", "first", ConfigurableLevel.of(helper.getLevel()), BASE + 11, BASE);
        var second = new AtlantisChunk("atlantis_test", "second", ConfigurableLevel.of(helper.getLevel()), BASE + 11, BASE);
        AtlantisChunkLoader.load(first);
        AtlantisChunkLoader.load(second);

        AtlantisChunkLoader.unload(first);

        afterTicketUpdate(helper, () -> {
            assertForced(helper, second.pos(), true);
            helper.assertFalse(first.isForced(), "first owner still forces the chunk");
            helper.assertTrue(second.isForced(), "second owner no longer forces the chunk");
        }, () -> AtlantisChunkLoader.unload(second));
    }

    /**
     * Checks that changing the coordinates of a loaded chunk forces the new position, releases the old one and keeps
     * the chunk stored as permanent.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void settersMoveTheForcedChunkAndKeepItStored(GameTestHelper helper) {
        var chunk = chunk(helper, 3, 0);
        var before = chunk.pos();
        AtlantisChunkLoader.load(chunk, true);

        chunk.setX(chunk.x() + 1);
        chunk.setZ(chunk.z() + 1);

        afterTicketUpdate(helper, () -> {
            assertForced(helper, before, false);
            assertForced(helper, chunk.pos(), true);
            helper.assertTrue(storage().permanentChunks().contains(chunk), "chunk is no longer stored as permanent");
            helper.assertFalse(storage().transientChunks().contains(chunk), "chunk became transient");
        }, () -> AtlantisChunkLoader.unload(chunk));
    }

    /**
     * Checks that changing the coordinates of a chunk that was not loaded does not store it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void settersOfAnUnstoredChunkDoNotStoreIt(GameTestHelper helper) {
        var chunk = chunk(helper, 5, 0);

        chunk.setX(chunk.x() + 1);

        try {
            helper.assertFalse(storage().permanentChunks().contains(chunk), "stored as permanent");
            helper.assertFalse(storage().transientChunks().contains(chunk), "stored as transient");
        } finally {
            AtlantisChunkLoader.unload(chunk);
        }

        helper.succeed();
    }

    /**
     * Checks that changing the coordinates of a chunk that was not force-loaded does not force-load it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void settersOfAnUnforcedChunkDoNotForceIt(GameTestHelper helper) {
        var chunk = chunk(helper, 7, 0);

        chunk.setX(chunk.x() + 1);
        chunk.setZ(chunk.z() + 1);

        afterTicketUpdate(helper, () -> {
            assertForced(helper, chunk.pos(), false);
            helper.assertFalse(chunk.isForced(), "isForced");
        }, () -> AtlantisChunkLoader.unload(chunk));
    }

    /**
     * Checks that {@link AtlantisChunkLoader#setup} releases and removes the transient chunks, but keeps the permanent
     * chunk forced and stored.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = SETUP_BATCH)
    public static void setupDropsTransientChunksAndKeepsPermanentOnes(GameTestHelper helper) {
        var first = chunk(helper, 0, 1);
        var second = chunk(helper, 1, 1);
        var permanent = chunk(helper, 2, 1);
        AtlantisChunkLoader.load(first);
        AtlantisChunkLoader.load(second);
        AtlantisChunkLoader.load(permanent, true);

        AtlantisChunkLoader.setup(Runnable::run);

        afterTicketUpdate(helper, () -> {
            assertForced(helper, first.pos(), false);
            assertForced(helper, second.pos(), false);
            assertForced(helper, permanent.pos(), true);
            helper.assertTrue(storage().transientChunks().isEmpty(), "transient chunks were kept");
            helper.assertTrue(storage().permanentChunks().contains(permanent), "permanent chunk was dropped");
        }, () -> AtlantisChunkLoader.unload(permanent));
    }

    /**
     * Creates a chunk in the test level. The coordinates are offset by {@link #BASE}, so the chunk is far from the
     * test structures.
     *
     * @param helper the helper of the running test
     * @param x the x offset of the chunk
     * @param z the z offset of the chunk
     * @return the chunk, which is not loaded yet
     */
    private static AtlantisChunk chunk(GameTestHelper helper, int x, int z) {
        return new AtlantisChunk("atlantis_test", ConfigurableLevel.of(helper.getLevel()), BASE + x, BASE + z);
    }

    /**
     * @return the chunk storage of Atlantis
     */
    private static AtlantisChunkStorage storage() {
        return AtlantisChunkStorage.getInstance();
    }

    /**
     * Runs the checks after the level applied the ticket changes, then runs the cleanup and lets the test succeed.
     * The cleanup also runs when a check fails.
     *
     * @param helper the helper of the running test
     * @param checks the checks of the test
     * @param cleanup the cleanup of the test
     */
    private static void afterTicketUpdate(GameTestHelper helper, Runnable checks, Runnable cleanup) {
        helper.runAfterDelay(TICKET_UPDATE_DELAY, () -> {
            try {
                checks.run();
            } finally {
                cleanup.run();
            }

            helper.succeed();
        });
    }

    /**
     * @param helper the helper of the running test
     * @param pos the position of the chunk
     * @return the text of the tickets of the chunk in the test level
     */
    private static String tickets(GameTestHelper helper, ChunkPos pos) {
        return helper.getLevel().getChunkSource().chunkMap.getDistanceManager().getTicketDebugString(pos.toLong());
    }

    /**
     * Checks that the chunk at the position has a ticket of Atlantis, or has none. The vanilla force flag must stay
     * unset, because Atlantis no longer uses it.
     *
     * @param helper the helper of the running test
     * @param pos the position of the chunk
     * @param forced {@code true} if the chunk must have a ticket of Atlantis
     */
    private static void assertForced(GameTestHelper helper, ChunkPos pos, boolean forced) {
        helper.assertValueEqual(tickets(helper, pos).contains("Ticket[atlantis "), forced, "ticket of Atlantis on " + pos);

        if (forced) {
            helper.assertFalse(helper.getLevel().getForcedChunks().contains(pos.toLong()), "vanilla force flag set on " + pos);
        }
    }
}
