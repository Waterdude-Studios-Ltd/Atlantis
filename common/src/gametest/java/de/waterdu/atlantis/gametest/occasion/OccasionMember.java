package de.waterdu.atlantis.gametest.occasion;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.occasion.Moment;
import de.waterdu.atlantis.occasion.Occasion;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.level.ConfigurableLevel;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.level.LocalPosition;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * A player of a test, who starts at {@link #HOME}, and the addon that builds the occasions of the test.
 */
final class OccasionMember {

    static final BlockPos RECOVERY = new BlockPos(1, 2, 1);
    static final BlockPos HOME = new BlockPos(2, 2, 2);
    static final BlockPos ARENA = new BlockPos(3, 2, 3);
    static final long LONG_TIMEOUT = 3_600_000L;

    private final GameTestHelper helper;
    final MinecraftServer server;
    final GameProfile profile = new GameProfile(UUID.randomUUID(), "test-mock-player");
    final PlayerReference reference = PlayerReference.get(this.profile.getId());
    final String addon = "occasion_recovery_" + this.profile.getId().toString().substring(0, 8);
    ServerPlayer player;

    /**
     * Logs the player in.
     *
     * @param helper the GameTest helper
     */
    OccasionMember(GameTestHelper helper) {
        this.helper = helper;
        this.server = helper.getLevel().getServer();
        this.player = GameTestPlayers.mock(helper, this.profile);
        this.goTo(HOME);
    }

    /**
     * @return the builder of an occasion with one moment, which starts at {@link #ARENA}
     */
    Moment.Builder arena() {
        return Occasion.builder().recoveryPosition(OccasionMember.position(this.helper, RECOVERY)).newMoment().startPosition(OccasionMember.position(this.helper, ARENA));
    }

    /**
     * Builds an occasion as the addon and adds the player.
     *
     * @param moment the builder of the last moment of the occasion
     * @return the occasion
     */
    Occasion build(Moment.Builder moment) {
        var occasion = AddonOwnership.runAs(this.addon, () -> moment.timeout(LONG_TIMEOUT).build().build());
        occasion.addMembers(this.reference);
        return occasion;
    }

    /**
     * Builds an occasion, adds the player and teleports them to the start.
     *
     * @param moment the builder of the last moment of the occasion
     * @return the occasion
     */
    Occasion join(Moment.Builder moment) {
        var occasion = this.build(moment);
        occasion.teleportToStart(this.player);
        return occasion;
    }

    /**
     * Teleports the player.
     *
     * @param relative the block position, relative to the test structure
     */
    void goTo(BlockPos relative) {
        OccasionMember.position(this.helper, relative).teleport(this.player);
    }

    /**
     * Saves the players as an autosave does.
     *
     * @return the player file
     */
    byte[] save() {
        this.server.getPlayerList().saveAll();
        try {
            return Files.readAllBytes(this.file());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Simulates a crash: the player is gone, the occasions of the addon are forgotten, and the player file is the one of
     * the last save.
     *
     * @param saved the player file of the last save
     */
    void crash(byte[] saved) {
        GameTestPlayers.logOut(this.player);
        this.forget();
        try {
            Files.write(this.file(), saved);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Tears the addon down, which discards its occasions.
     */
    void forget() {
        OccasionMember.tearDown(this.addon);
    }

    /**
     * Tears an addon of a test down.
     *
     * @param addon the ID of the addon
     */
    static void tearDown(String addon) {
        var context = AddonContext.detach(addon);
        if (context != null) {
            context.teardown();
        }
    }

    /**
     * Logs the player in again.
     */
    void logIn() {
        this.player = GameTestPlayers.mock(this.helper, this.profile);
    }

    /**
     * Respawns the player as the button of the death screen does.
     */
    void respawn() {
        this.player = this.server.getPlayerList().respawn(this.player, false, Entity.RemovalReason.KILLED);
        this.player.connection.player = this.player;
    }

    /**
     * Logs the player in, checks where they are, and logs them out.
     *
     * @param relative the expected block position, relative to the test structure
     */
    void logInAndAssertAt(BlockPos relative) {
        this.logIn();
        this.assertAt(relative);
        GameTestPlayers.logOut(this.player);
    }

    /**
     * Logs the player in, checks that they are at the world spawn, and logs them out.
     */
    void logInAndAssertAtSpawn() {
        this.logIn();
        this.assertAtSpawn();
        GameTestPlayers.logOut(this.player);
    }

    /**
     * Fails the test if the player is not at the world spawn.
     */
    void assertAtSpawn() {
        var spawn = ServerUtils.spawnPoint().position().getBlockPos();
        this.helper.assertTrue(this.player.blockPosition().equals(spawn), "player is at " + this.player.blockPosition() + ", not at the spawn " + spawn);
    }

    /**
     * Fails the test if the player is not in the block.
     *
     * @param relative the expected block position, relative to the test structure
     */
    void assertAt(BlockPos relative) {
        var expected = this.helper.absolutePos(relative);
        this.helper.assertTrue(this.player.blockPosition().equals(expected), "player is at " + this.player.blockPosition() + ", not " + expected);
    }

    /**
     * Fails the test if the player is in the block.
     *
     * @param relative the block position, relative to the test structure
     */
    void assertNotAt(BlockPos relative) {
        this.helper.assertFalse(this.player.blockPosition().equals(this.helper.absolutePos(relative)), "player is still at " + this.player.blockPosition());
    }

    /**
     * @return the file with the saved data of the player
     */
    private Path file() {
        return this.server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(this.profile.getId() + ".dat");
    }

    /**
     * Creates a level position at the center of a block in the test structure.
     *
     * @param helper the GameTest helper
     * @param relative the block position, relative to the test structure
     * @return the level position at the horizontal center of the block
     */
    static LevelPosition position(GameTestHelper helper, BlockPos relative) {
        var absolute = helper.absolutePos(relative);
        return LevelPosition.of(ConfigurableLevel.of(helper.getLevel()), new LocalPosition(absolute.getX() + 0.5, absolute.getY(), absolute.getZ() + 0.5));
    }
}
