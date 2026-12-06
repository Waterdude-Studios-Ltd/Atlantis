package de.waterdu.atlantis.playerdata;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests when {@link AtlantisPlayer} looks up the skin of a player again.
 */
@ExtendWith(AtlantisTestEnvironment.class)
class AtlantisPlayerTest {

    /**
     * Checks that a missing skin is looked up once, then again only after the retry time, not on every call.
     */
    @Test
    void aMissingSkinWaitsForTheRetryTime() {
        var player = new AtlantisPlayer();
        player.setUUID(UUID.randomUUID());
        var retry = TimeUnit.SECONDS.toMillis(Settings.get().getMissingSkinRetrySeconds());

        assertThat(player.shouldLookupSkin(1000)).as("never looked up").isTrue();
        player.markSkinLookup(1000);

        assertThat(player.shouldLookupSkin(2000)).as("looked up a moment ago").isFalse();
        assertThat(player.shouldLookupSkin(1000 + retry)).as("after the retry time").isTrue();
    }

    /**
     * Checks that a name or UUID lookup starts again only a minute after the last one.
     */
    @Test
    void aLookupWaitsAMinute() {
        assertThat(AtlantisPlayer.canLookUp(-1, 1000)).as("never looked up").isTrue();
        assertThat(AtlantisPlayer.canLookUp(1000, 2000)).as("looked up a moment ago").isFalse();
        assertThat(AtlantisPlayer.canLookUp(1000, 1000 + TimeUnit.MINUTES.toMillis(1))).as("a minute later").isTrue();
    }

    /**
     * Checks that a player without a UUID is never looked up.
     */
    @Test
    void aPlayerWithoutAUuidIsNotLookedUp() {
        assertThat(new AtlantisPlayer().shouldLookupSkin(1000)).isFalse();
    }
}
