package de.waterdu.atlantis.gametest.file;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.file.AtlantisData;
import de.waterdu.atlantis.file.ReadFailureException;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.playerdata.AtlantisPlayer;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import net.minecraft.Util;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Items;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Atlantis' own player data on join and leave, and the name cache. Each test uses its own player names, because
 * every default mock player is called "test-mock-player".
 */
public final class PlayerDataGameTest {

    private static final String BATCH = "atlantis_player_data";
    private static final int TIMEOUT = 100000;
    private static final long MARKED_LOGIN = 1234567890123L;

    /**
     * Prevents instantiation.
     */
    private PlayerDataGameTest() {}

    /**
     * Checks that a joining player's name and UUID are in the name cache in both directions.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void joiningRecordsTheName(GameTestHelper helper) {
        var profile = profile();

        var player = GameTestPlayers.mock(helper, profile);

        try {
            helper.assertValueEqual(UUIDNameCache.get(profile.getName()), profile.getId(), "uuid of the name");
            helper.assertValueEqual(UUIDNameCache.get(profile.getId()), profile.getName(), "name of the uuid");
        } finally {
            GameTestPlayers.logOut(player);
        }

        helper.succeed();
    }

    /**
     * Checks that a name added for a second UUID moves to that UUID, and that the first UUID has an empty name.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aNameTakenOverByAnotherPlayerMovesToThem(GameTestHelper helper) {
        var name = name();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();

        UUIDNameCache.add(name, first);
        UUIDNameCache.add(name, second);

        helper.assertValueEqual(UUIDNameCache.get(name), second, "uuid of the name");
        helper.assertValueEqual(UUIDNameCache.get(second), name, "name of the new owner");
        helper.assertValueEqual(UUIDNameCache.get(first), "", "name of the old owner");
        helper.succeed();
    }

    /**
     * Checks that a UUID added with a new name has only the new name, and that the old name has the nil UUID.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aRenamedPlayerKeepsOnlyTheNewName(GameTestHelper helper) {
        var uuid = UUID.randomUUID();
        var oldName = name();
        var newName = name();

        UUIDNameCache.add(oldName, uuid);
        UUIDNameCache.add(newName, uuid);

        helper.assertValueEqual(UUIDNameCache.get(uuid), newName, "name of the uuid");
        helper.assertValueEqual(UUIDNameCache.get(newName), uuid, "uuid of the new name");
        helper.assertValueEqual(UUIDNameCache.get(oldName), Util.NIL_UUID, "uuid of the old name");
        helper.succeed();
    }

    /**
     * Checks that {@link AtlantisData#headItem} gives a plain head for an unknown UUID, and does not create player data
     * for it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void headItemDoesNotCreatePlayerData(GameTestHelper helper) {
        var uuid = UUID.randomUUID();

        var read = new AtomicBoolean();

        helper.assertTrue(AtlantisData.headItem(uuid).is(Items.PLAYER_HEAD), "not a player head");
        Atlantis.CONFIG.get(AtlantisPlayer.class, uuid).whenComplete((data, err) -> read.set(true));

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(read.get(), "storage has not answered"))
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> helper.assertFalse(Atlantis.CONFIG.contains(AtlantisPlayer.class, uuid), "player data was created"))
                .thenSucceed();
    }

    /**
     * Checks that a joining player gets {@link AtlantisPlayer} data with its UUID, its name and a last login time.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void joiningCreatesAtlantisPlayerData(GameTestHelper helper) {
        var profile = profile();
        var player = GameTestPlayers.mock(helper, profile);
        var data = new AtomicReference<AtlantisPlayer>();
        AtlantisData.get(player).thenAccept(data::set);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(data.get() != null, "no player data"))
                .thenWaitUntil(() -> helper.assertTrue(data.get().lastLogin() > 0, "last login not recorded"))
                .thenExecute(() -> {
                    helper.assertValueEqual(data.get().uuid(), profile.getId(), "uuid");
                    helper.assertValueEqual(data.get().name(), profile.getName(), "name");
                })
                .thenExecute(() -> GameTestPlayers.logOut(player))
                .thenSucceed();
    }

    /**
     * Checks that the logout writes the player data: a change right before it is in the file when the writes that ran after
     * the logout ended. The change is not queued, so the autosave does not write it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void leavingSavesThePlayerData(GameTestHelper helper) {
        var profile = profile();
        var player = GameTestPlayers.mock(helper, profile);
        var file = Mods.modLoader().configDir().resolve(Atlantis.ID).resolve("players").resolve(profile.getId() + ".json");
        var data = new AtomicReference<AtlantisPlayer>();
        var written = new AtomicReference<CompletableFuture<Boolean>>();
        AtlantisData.get(player).thenAccept(data::set);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(data.get() != null, "no player data"))
                .thenExecute(() -> {
                    data.get().setLastLogin(MARKED_LOGIN);
                    GameTestPlayers.logOut(player);
                    written.set(Atlantis.CONFIG.config(AtlantisPlayer.class).awaitWrites());
                })
                .thenWaitUntil(() -> helper.assertTrue(written.get().isDone(), "the writes did not end"))
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(Files.readString(file).contains(String.valueOf(MARKED_LOGIN)), "the file does not have the data of the logout");
                    } catch (IOException e) {
                        throw new GameTestAssertException("The logout did not write " + file + ": " + e);
                    }
                })
                .thenSucceed();
    }

    /**
     * Checks that a player whose data file does not parse logs in, plays and logs out, and that the file stays byte
     * for byte as it was, with its name. The player gets no data, and new data that code makes is not saved over the
     * file.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aBrokenFileStaysThroughLoginAndLogout(GameTestHelper helper) {
        var profile = profile();
        var players = Mods.modLoader().configDir().resolve(Atlantis.ID).resolve("players");
        var file = players.resolve(profile.getId() + ".json");
        byte[] bytes;
        try {
            Files.createDirectories(players);
            Files.writeString(file, "{\"uuid\": \"" + profile.getId() + "\", \"name\": [");
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            throw new GameTestAssertException("Could not write the broken file: " + e.getMessage());
        }

        var player = GameTestPlayers.mock(helper, profile);
        var error = new AtomicReference<Throwable>();
        AtlantisData.get(player).whenComplete((data, err) -> error.set(err));

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(error.get() != null, "the read of the broken file did not fail"))
                .thenExecute(() -> {
                    helper.assertTrue(error.get().getCause() instanceof ReadFailureException, "not a read failure: " + error.get());
                    helper.assertTrue(Atlantis.CONFIG.loadedData(AtlantisPlayer.class, player) == null, "the player has data");
                    helper.assertTrue(Atlantis.CONFIG.readFailures().containsKey("players/" + profile.getId() + ".json"), "the failure is not recorded");
                    player.teleportTo(player.getX() + 1, player.getY(), player.getZ());
                })
                .thenIdle(10)
                .thenExecute(() -> GameTestPlayers.logOut(player))
                .thenExecute(() -> Atlantis.CONFIG.config(AtlantisPlayer.class).flushNow())
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(Arrays.equals(Files.readAllBytes(file), bytes), "the broken file changed");
                        try (var files = Files.list(players)) {
                            helper.assertTrue(files.noneMatch(path -> path.getFileName().toString().startsWith(profile.getId() + ".json.")), "the broken file got another name");
                        }
                    } catch (IOException e) {
                        throw new GameTestAssertException("Could not read the broken file: " + e.getMessage());
                    }
                })
                .thenSucceed();
    }

    /**
     * Creates a profile with a random UUID and a random name.
     *
     * @return the profile
     */
    private static GameProfile profile() {
        return new GameProfile(UUID.randomUUID(), name());
    }

    /**
     * Creates a random player name of 14 characters that starts with {@code gt}.
     *
     * @return the name
     */
    private static String name() {
        return "gt" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
