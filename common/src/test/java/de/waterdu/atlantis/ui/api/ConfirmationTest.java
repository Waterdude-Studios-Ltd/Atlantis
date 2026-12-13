package de.waterdu.atlantis.ui.api;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the state of a button that needs two clicks.
 */
class ConfirmationTest {

    /**
     * Checks that the first press arms, a second press in time confirms, and a press after the time arms again.
     */
    @Test
    void aConfirmationNeedsTwoPressesInTime() {
        var confirmation = new Confirmation(1000);

        assertThat(confirmation.press(0)).isFalse();
        assertThat(confirmation.isArmed(500)).isTrue();
        assertThat(confirmation.press(500)).isTrue();
        assertThat(confirmation.isArmed(500)).isFalse();
        assertThat(confirmation.press(2000)).isFalse();
        assertThat(confirmation.expire(2500)).isFalse();
        assertThat(confirmation.expire(3000)).isTrue();
        assertThat(confirmation.expire(3100)).isFalse();
        assertThat(confirmation.press(3100)).isFalse();
    }
}
