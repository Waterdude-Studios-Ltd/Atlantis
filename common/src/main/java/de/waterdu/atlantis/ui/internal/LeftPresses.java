package de.waterdu.atlantis.ui.internal;

import org.jspecify.annotations.Nullable;

/**
 * Finds out if a {@code PICKUP_ALL} of the vanilla client stands for a press that the client did not send.
 * <p>
 * The client sends {@code PICKUP_ALL} when the player releases the second press of a double click. On a page, the client
 * predicts that each press picks the button item up, until the answer of the server empties the cursor again. If the
 * second press comes after the answer, the client sent it as {@code PICKUP}, and the {@code PICKUP_ALL} is an extra click.
 * If it comes before the answer, the cursor is full, and the client sends only the {@code PICKUP_ALL}. A press with a full
 * cursor that is no double click goes out at its release, and puts the item back. The client does not count it as the first
 * press of a double click.
 * <p>
 * Thus, the {@code PICKUP_ALL} is extra if the last two presses are quick and both picked the item up. If the lock dropped
 * the second one, the {@code PICKUP_ALL} takes its place.
 * <p>
 * The server does not see the time of the client, so the limit for quick presses is longer than that of the client. Thus, a
 * row of clicks with uneven pauses can lose a press if the ping is between the pauses: with a ping of 200 ms and presses at
 * 0, 300 and 450 ms, the client sends the first two and a {@code PICKUP_ALL} for the third, which counts as extra here. No
 * press runs twice in this case. A shorter limit would let a double click run three times on a slow connection.
 */
final class LeftPresses {

    private int slot;
    private @Nullable Press before;
    private @Nullable Press last;

    /**
     * Records a press of the left mouse button that the client sent.
     *
     * @param slot the slot
     * @param now the current time, in milliseconds
     * @param ran {@code true} if the press reached the handlers
     */
    void press(int slot, long now, boolean ran) {
        this.before = this.slot == slot ? this.last : null;
        this.slot = slot;
        this.last = new Press(now, true, ran);
    }

    /**
     * Records that the last press put the item of the cursor back.
     */
    void putBack() {
        if (this.last != null) {
            this.last = new Press(this.last.time(), false, this.last.ran());
        }
    }

    /**
     * Handles a {@code PICKUP_ALL}, and forgets the presses.
     *
     * @param slot the slot
     * @param limit the longest time between the two presses of a double click, as the server sees them, in milliseconds
     * @return {@code true} if the {@code PICKUP_ALL} stands for a press that did not reach the handlers
     */
    boolean release(int slot, long limit) {
        var first = this.before;
        var second = this.last;
        this.clear();
        if (second == null || this.slot != slot) {
            return false;
        }

        var sent = first != null && first.pickedUp() && second.pickedUp() && second.time() - first.time() < limit;
        return !sent || !second.ran();
    }

    /**
     * Forgets the presses, after a click that ends a double click.
     */
    void clear() {
        this.before = null;
        this.last = null;
    }

    /**
     * A press that the client sent.
     *
     * @param time the time, in milliseconds
     * @param pickedUp {@code true} if the client predicted that the press picks the item up
     * @param ran {@code true} if the press reached the handlers
     */
    private record Press(long time, boolean pickedUp, boolean ran) {}
}
