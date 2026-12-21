package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.level.LevelPosition;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests which members of an occasion get a recovery position when the server stops, and which one.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class OccasionStopTest {

    private static final LevelPosition ARENA = LevelPosition.of("minecraft:overworld", 500, 80, 500);
    private static final LevelPosition LOBBY = LevelPosition.of("minecraft:overworld", 10, 70, 10);
    private static final BlockPos SPAWN = new BlockPos(100, 65, 200);

    @TempDir
    private Path world;

    /**
     * Forgets the occasions and the recovery positions of the test.
     */
    @AfterEach
    void clear() {
        OccasionManager.onServerStopped();
        OccasionRecovery.unload();
    }

    /**
     * Checks that a member that the occasion never moved gets no recovery position, for example a player in a queue who
     * stands at their base.
     *
     * @param loader the test mod loader
     */
    @Test
    void aMemberThatWasNotMovedStays(TestModLoader loader) {
        this.start(loader);
        var member = PlayerReference.get(UUID.randomUUID());
        Occasion.builder().newMoment().build().build().addMembers(member);

        OccasionManager.onServerStopping();

        assertThat(OccasionRecovery.pop(member)).isNull();
    }

    /**
     * Checks that a member of an occasion that was built before the server had levels goes to the world spawn, not to a
     * guess of it.
     *
     * @param loader the test mod loader
     */
    @Test
    void theDefaultPositionIsTheSpawnAtTheStop(TestModLoader loader) {
        var member = PlayerReference.get(UUID.randomUUID());
        var occasion = Occasion.builder().newMoment().startPosition(ARENA).build().build();
        this.start(loader);
        occasion.addMembers(member);

        OccasionManager.onServerStopping();

        var recovery = OccasionRecovery.pop(member).getB();
        assertThat(BlockPos.containing(recovery.x(), recovery.y(), recovery.z())).isEqualTo(SPAWN);
    }

    /**
     * Checks that the entry has the index of the current moment, so that an occasion that is built again after the start
     * matches it.
     *
     * @param loader the test mod loader
     */
    @Test
    void theEntryHasTheCurrentMoment(TestModLoader loader) {
        this.start(loader);
        var member = PlayerReference.get(UUID.randomUUID());
        var occasion = Occasion.builder().recoveryPosition(LOBBY).newMoment().build().newMoment().startPosition(ARENA).build().build();
        occasion.addMembers(member);
        occasion.gotoMoment(1);

        OccasionManager.onServerStopping();

        var entry = OccasionRecovery.pop(member);
        assertThat(entry.getA()).isEqualTo(1);
        assertThat(entry.getB()).isEqualTo(LOBBY);
    }

    /**
     * Checks that a member that an earlier moment moved gets a recovery position, although the current moment has no start
     * position, and that a member who came later and was not moved gets none.
     *
     * @param loader the test mod loader
     */
    @Test
    void aMemberThatAnEarlierMomentMovedIsStored(TestModLoader loader) {
        this.start(loader);
        var moved = PlayerReference.get(UUID.randomUUID());
        var later = PlayerReference.get(UUID.randomUUID());
        var occasion = Occasion.builder().newMoment().startPosition(ARENA).build().newMoment().build().build();
        occasion.addMembers(moved);
        occasion.teleportAllToStart();
        occasion.gotoMoment(1);
        occasion.addMembers(later);

        OccasionManager.onServerStopping();

        assertThat(OccasionRecovery.pop(moved)).isNotNull();
        assertThat(OccasionRecovery.pop(later)).isNull();
    }

    /**
     * Checks that a recovery position that was set for one member counts for that member only.
     *
     * @param loader the test mod loader
     */
    @Test
    void aPositionOfOneMemberCountsForThatMember(TestModLoader loader) {
        this.start(loader);
        var moved = PlayerReference.get(UUID.randomUUID());
        var other = PlayerReference.get(UUID.randomUUID());
        var occasion = Occasion.builder().newMoment().build().build();
        occasion.addMembers(moved, other);
        occasion.setSpecificRecoveryPosition(moved, LOBBY);

        OccasionManager.onServerStopping();

        assertThat(OccasionRecovery.pop(moved).getB()).isEqualTo(LOBBY);
        assertThat(OccasionRecovery.pop(other)).isNull();
    }

    /**
     * Gives the loader a server with an overworld and the folder of the test.
     *
     * @param loader the test mod loader
     */
    private void start(TestModLoader loader) {
        var overworld = mock(ServerLevel.class);
        when(overworld.dimension()).thenReturn(Level.OVERWORLD);
        when(overworld.getSharedSpawnPos()).thenReturn(SPAWN);
        var server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        when(server.getPlayerList()).thenReturn(mock(PlayerList.class));
        when(server.overworld()).thenReturn(overworld);
        when(server.getWorldPath(LevelResource.ROOT)).thenReturn(this.world);
        loader.server(server);
    }
}
