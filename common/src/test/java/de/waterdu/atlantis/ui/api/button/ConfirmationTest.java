package de.waterdu.atlantis.ui.api.button;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the state of a button that needs two clicks.
 */
class ConfirmationTest {

    private static final long PAUSE = 300;

    private final UUID player = UUID.randomUUID();
    private final Confirmation confirmation = new Confirmation(1000);

    /**
     * Checks that the first click arms, a second click in time confirms, and a click after the time arms again.
     */
    @Test
    void aConfirmationNeedsTwoClicksInTime() {
        assertThat(this.click(0)).isEqualTo(Confirmation.Result.ARMED);
        assertThat(this.confirmation.isArmed(this.player, 500)).isTrue();
        assertThat(this.click(500)).isEqualTo(Confirmation.Result.CONFIRMED);
        assertThat(this.confirmation.isArmed(this.player, 500)).isFalse();
        assertThat(this.click(2000)).isEqualTo(Confirmation.Result.ARMED);
        assertThat(this.confirmation.expire(player -> 2500)).isEmpty();
        assertThat(this.confirmation.expire(player -> 3000)).containsExactly(this.player);
        assertThat(this.confirmation.expire(player -> 3100)).isEmpty();
        assertThat(this.click(3100)).isEqualTo(Confirmation.Result.ARMED);
    }

    /**
     * Checks that quick clicks and the parts of a double click neither confirm nor arm, and that the pause counts from
     * the last click.
     */
    @Test
    void quickClicksDoNotConfirm() {
        assertThat(this.confirmation.click(this.player, 0, PAUSE, true)).isEqualTo(Confirmation.Result.IGNORED);
        assertThat(this.click(0)).isEqualTo(Confirmation.Result.ARMED);
        assertThat(this.confirmation.click(this.player, 100, PAUSE, true)).isEqualTo(Confirmation.Result.IGNORED);
        assertThat(this.click(350)).isEqualTo(Confirmation.Result.IGNORED);
        assertThat(this.confirmation.click(this.player, 700, PAUSE, true)).isEqualTo(Confirmation.Result.IGNORED);
        assertThat(this.click(999)).isEqualTo(Confirmation.Result.IGNORED);
        assertThat(this.confirmation.isArmed(this.player, 1000)).isFalse();
    }

    /**
     * Checks that a click of another player does not confirm.
     */
    @Test
    void eachPlayerConfirmsAlone() {
        assertThat(this.click(0)).isEqualTo(Confirmation.Result.ARMED);
        assertThat(this.confirmation.click(UUID.randomUUID(), 500, PAUSE, false)).isEqualTo(Confirmation.Result.ARMED);
        assertThat(this.click(600)).isEqualTo(Confirmation.Result.CONFIRMED);
    }

    /**
     * Clicks once as the player.
     *
     * @param now the time of the click
     * @return what the click did
     */
    private Confirmation.Result click(long now) {
        return this.confirmation.click(this.player, now, PAUSE, false);
    }
}
