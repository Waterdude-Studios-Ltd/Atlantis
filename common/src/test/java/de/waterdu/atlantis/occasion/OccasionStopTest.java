package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.collection.Pair;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.server.WorldFiles;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests which members of an occasion get a mark in their saved data, and which recovery position it has. A stop and a crash
 * of the server use the same mark.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class OccasionStopTest {

    private static final LevelPosition ARENA = LevelPosition.of("minecraft:overworld", 500, 80, 500);
    private static final LevelPosition LOBBY = LevelPosition.of("minecraft:overworld", 10, 70, 10);
    private static final BlockPos SPAWN = new BlockPos(100, 65, 200);
    private static final String OLD_FILE = """
            {"recovery": {
              "%s": {"a": 2, "b": {"level": "minecraft:overworld", "position": {"x": 10.0, "y": 70.0, "z": 10.0, "xRot": 0.0, "yRot": 0.0}}},
              "%s": {"a": -1, "b": {"level": "minecraft:overworld", "position": {"x": 500.0, "y": 80.0, "z": 500.0, "xRot": 0.0, "yRot": 0.0}}}
            }}""";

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
     * Checks that a member that the occasion never moved gets no mark, for example a player in a queue who stands at their
     * base.
     *
     * @param loader the test mod loader
     */
    @Test
    void aMemberThatWasNotMovedHasNoMark(TestModLoader loader) {
        this.start(loader);
        var member = PlayerReference.get(UUID.randomUUID());
        var occasion = Occasion.builder().newMoment().build().build();
        occasion.addMembers(member);

        assertThat(OccasionStopTest.saved(member)).isNull();
    }

    /**
     * Checks that the mark of a member without a recovery position has none, so that the login uses the world spawn of that
     * time.
     *
     * @param loader the test mod loader
     */
    @Test
    void theMarkHasNoPositionWhenNoneWasSet(TestModLoader loader) {
        this.start(loader);
        var member = PlayerReference.get(UUID.randomUUID());
        var occasion = Occasion.builder().newMoment().startPosition(ARENA).build().build();
        occasion.addMembers(member);

        assertThat(OccasionStopTest.saved(member)).isEqualTo(new OccasionMark(occasion.uuid(), null));
        assertThat(occasion.recoveryPosition(member).position().getBlockPos()).isEqualTo(SPAWN);
    }

    /**
     * Checks that the mark has the UUID and the recovery position of the occasion.
     *
     * @param loader the test mod loader
     */
    @Test
    void theMarkHasTheRecoveryPositionOfTheOccasion(TestModLoader loader) {
        this.start(loader);
        var member = PlayerReference.get(UUID.randomUUID());
        var occasion = Occasion.builder().recoveryPosition(LOBBY).newMoment().startPosition(ARENA).build().build();
        occasion.addMembers(member);

        assertThat(OccasionStopTest.saved(member)).isEqualTo(new OccasionMark(occasion.uuid(), LOBBY));
    }

    /**
     * Checks that a member that an earlier moment moved gets a mark, although the current moment has no start position, and
     * that a member who came later and was not moved gets none.
     *
     * @param loader the test mod loader
     */
    @Test
    void aMemberThatAnEarlierMomentMovedHasAMark(TestModLoader loader) {
        this.start(loader);
        var moved = PlayerReference.get(UUID.randomUUID());
        var later = PlayerReference.get(UUID.randomUUID());
        var occasion = Occasion.builder().newMoment().startPosition(ARENA).build().newMoment().build().build();
        occasion.addMembers(moved);
        occasion.teleportAllToStart();
        occasion.gotoMoment(1);
        occasion.addMembers(later);

        assertThat(OccasionStopTest.saved(moved)).isNotNull();
        assertThat(OccasionStopTest.saved(later)).isNull();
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

        assertThat(OccasionStopTest.saved(moved)).isEqualTo(new OccasionMark(occasion.uuid(), LOBBY));
        assertThat(OccasionStopTest.saved(other)).isNull();
    }

    /**
     * Checks that a member of an arena who also joined a queue keeps the mark of the arena.
     *
     * @param loader the test mod loader
     */
    @Test
    void aQueueDoesNotHideTheArena(TestModLoader loader) {
        this.start(loader);
        var member = PlayerReference.get(UUID.randomUUID());
        var arena = Occasion.builder().recoveryPosition(LOBBY).newMoment().startPosition(ARENA).build().build();
        var queue = Occasion.builder().newMoment().build().build();
        arena.addMembers(member);
        queue.addMembers(member);

        assertThat(OccasionStopTest.saved(member)).isEqualTo(new OccasionMark(arena.uuid(), LOBBY));
    }

    /**
     * Checks that a member who was removed has no mark any more, and that a mark that no login used yet is saved again.
     *
     * @param loader the test mod loader
     */
    @Test
    void aRemovedMemberHasNoMarkAndALoadedOneStays(TestModLoader loader) {
        this.start(loader);
        var member = PlayerReference.get(UUID.randomUUID());
        var occasion = Occasion.builder().recoveryPosition(LOBBY).newMoment().startPosition(ARENA).build().build();
        occasion.addMembers(member);
        occasion.removeMember(member);
        var loaded = new OccasionMark(UUID.randomUUID(), ARENA);
        var data = new CompoundTag();

        OccasionManager.saveMark(member, loaded, data);

        assertThat(OccasionStopTest.saved(member)).isNull();
        assertThat(OccasionMark.read(data)).isEqualTo(loaded);
    }

    /**
     * Checks that an old {@code occasions.json} reads as it is, and that a new entry of a member who was removed while
     * offline has the number {@code -1}.
     *
     * @param loader the test mod loader
     * @throws IOException if the file cannot be written
     */
    @Test
    void anOldFileStillReads(TestModLoader loader) throws IOException {
        this.start(loader);
        var stopped = PlayerReference.get(UUID.randomUUID());
        var removed = PlayerReference.get(UUID.randomUUID());
        var member = PlayerReference.get(UUID.randomUUID());
        var file = WorldFiles.folder(this.world).resolve("occasions.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, OLD_FILE.formatted(stopped.uuid(), removed.uuid()));

        OccasionRecovery.load(ServerUtils.server());
        var occasion = Occasion.builder().recoveryPosition(LOBBY).newMoment().build().build();
        occasion.addMembers(member);
        occasion.removeMember(member);
        OccasionRecovery.load(ServerUtils.server());

        assertThat(OccasionRecovery.pop(stopped)).isEqualTo(Pair.of(2, LOBBY));
        assertThat(OccasionRecovery.pop(removed)).isEqualTo(Pair.of(-1, ARENA));
        assertThat(OccasionRecovery.pop(member)).isEqualTo(Pair.of(-1, LOBBY));
    }

    /**
     * Saves the mark of a player as the save of the player data does.
     *
     * @param member the player
     * @return the mark in the saved data, or {@code null} if it has none
     */
    private static @Nullable OccasionMark saved(PlayerReference member) {
        var data = new CompoundTag();
        OccasionManager.saveMark(member, null, data);
        return OccasionMark.read(data);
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
