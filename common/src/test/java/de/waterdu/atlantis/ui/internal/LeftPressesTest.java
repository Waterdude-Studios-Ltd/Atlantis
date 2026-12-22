package de.waterdu.atlantis.ui.internal;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests which {@code PICKUP_ALL} clicks stand for a press, with a model of the vanilla client.
 */
class LeftPressesTest {

    private static final long LIMIT = 500;

    /**
     * Checks that a release after two quick presses is extra, unless the lock dropped the second one.
     */
    @Test
    void aReleaseAfterTwoQuickPressesIsExtra() {
        var presses = new LeftPresses();
        presses.press(4, 0, true);
        presses.press(4, 150, true);

        assertThat(presses.release(4, LIMIT)).isFalse();

        presses.press(4, 1000, true);
        presses.press(4, 1150, false);

        assertThat(presses.release(4, LIMIT)).isTrue();
    }

    /**
     * Checks that a release after one press stands for the second press, and that a release without a press on the slot
     * stands for nothing.
     */
    @Test
    void aReleaseAfterOnePressStandsForTheSecond() {
        var presses = new LeftPresses();
        presses.press(4, 0, true);

        assertThat(presses.release(4, LIMIT)).isTrue();
        assertThat(presses.release(4, LIMIT)).isFalse();

        presses.press(4, 1000, true);

        assertThat(presses.release(5, LIMIT)).isFalse();
    }

    /**
     * Checks that slow and quick clicks at each ping give exactly one run for each press that the client sends, and never
     * more, also with network times that change.
     */
    @Test
    void eachPressRunsOnceAtEachPing() {
        for (var ping = 0; ping <= 600; ping += 20) {
            for (var gap = 80; gap <= 400; gap += 20) {
                for (var hold = 30; hold <= gap - 30 && hold <= 90; hold += 30) {
                    for (var seed = 0; seed < 5; seed++) {
                        var client = new Client(ping, new Random(seed));
                        client.click(12, gap, hold);

                        assertThat(client.runs).as("ping %s, gap %s, hold %s, seed %s", ping, gap, hold, seed).containsExactlyElementsOf(client.sent);
                    }
                }
            }
        }
    }

    /**
     * Records a known limit: in a row of clicks with uneven pauses at a ping between the pauses, the {@code PICKUP_ALL}
     * stands for the third press, which the client did not send, but counts as extra. The press is lost, and none runs
     * twice.
     */
    @Test
    void anUnevenRowOfClicksLosesAPress() {
        var client = new Client(200, new Random(0));
        client.click(new int[]{0, 300, 450}, 60);

        assertThat(client.sent).containsExactly(0, 1, 2);
        assertThat(client.runs).containsExactly(0, 1);
    }

    /**
     * The mouse handling of the vanilla container screen on one slot with a button item, and a server that empties the
     * cursor after each click.
     */
    private static final class Client {

        private final int ping;
        private final Random random;
        private final PriorityQueue<Event> events = new PriorityQueue<>();
        private final LeftPresses presses = new LeftPresses();
        private final List<Integer> sent = new ArrayList<>();
        private final List<Integer> runs = new ArrayList<>();
        private int order;
        private boolean full;
        private boolean item = true;
        private boolean doubleClick;
        private boolean skipRelease;
        private boolean dragging;
        private double lastClick = Double.NEGATIVE_INFINITY;
        private double lastArrival;
        private double now;

        /**
         * Creates the client.
         *
         * @param ping the round trip time, in milliseconds
         * @param random gives the changes of the times
         */
        private Client(int ping, Random random) {
            this.ping = ping;
            this.random = random;
        }

        /**
         * Clicks the slot, and runs until nothing is left to do.
         *
         * @param count the number of clicks
         * @param gap the time between two clicks
         * @param hold the time between a press and its release
         */
        private void click(int count, int gap, int hold) {
            var time = 0D;
            for (var index = 0; index < count; index++) {
                var press = index;
                this.at(time, () -> this.press(press));
                this.at(time + hold, () -> this.release(press));
                time += gap + this.random.nextDouble(-10, 10);
            }

            this.run();
        }

        /**
         * Clicks the slot at given times, and runs until nothing is left to do.
         *
         * @param times the times of the presses
         * @param hold the time between a press and its release
         */
        private void click(int[] times, int hold) {
            for (var index = 0; index < times.length; index++) {
                var press = index;
                this.at(times[index], () -> this.press(press));
                this.at(times[index] + hold, () -> this.release(press));
            }

            this.run();
        }

        /**
         * Runs the events in the order of their times until none is left.
         */
        private void run() {
            while (!this.events.isEmpty()) {
                this.now = this.events.peek().time();
                this.events.poll().action().run();
            }
        }

        /**
         * Presses the mouse button.
         *
         * @param press the number of the press
         */
        private void press(int press) {
            this.doubleClick = this.now - this.lastClick < 250;
            this.skipRelease = false;
            if (!this.dragging) {
                if (this.full) {
                    this.dragging = true;
                } else {
                    this.full = this.item;
                    this.item = false;
                    this.skipRelease = true;
                    this.send(press, false, this.full);
                }
            }

            this.lastClick = this.now;
        }

        /**
         * Releases the mouse button.
         *
         * @param press the number of the press
         */
        private void release(int press) {
            if (this.doubleClick) {
                this.doubleClick = false;
                this.lastClick = Double.NEGATIVE_INFINITY;
                this.send(press, true, this.full);
            } else {
                if (this.skipRelease) {
                    this.skipRelease = false;
                    return;
                }

                if (this.full) {
                    this.full = false;
                    this.item = true;
                    this.send(press, false, false);
                }
            }

            if (!this.full) {
                this.lastClick = Double.NEGATIVE_INFINITY;
            }

            this.dragging = false;
        }

        /**
         * Sends a click, which the server handles and answers.
         *
         * @param press the number of the press
         * @param all {@code true} for a {@code PICKUP_ALL}
         * @param cursor {@code true} if the cursor is full after the click
         */
        private void send(int press, boolean all, boolean cursor) {
            if (!this.sent.contains(press)) {
                this.sent.add(press);
            }

            this.lastArrival = Math.max(this.lastArrival, this.now + this.ping / 2D + this.random.nextDouble(15));
            this.at(this.lastArrival, () -> {
                if (!all) {
                    this.runs.add(press);
                    this.presses.press(4, (long) this.now, true);
                    if (!cursor) {
                        this.presses.putBack();
                    }
                } else if (this.presses.release(4, LIMIT)) {
                    this.runs.add(press);
                }

                this.at(this.now + this.ping / 2D, () -> {
                    this.full = false;
                    this.item = true;
                });
            });
        }

        /**
         * Runs an action at a time.
         *
         * @param time the time, in milliseconds
         * @param action the action
         */
        private void at(double time, Runnable action) {
            this.events.add(new Event(time, this.order++, action));
        }
    }

    /**
     * An action at a time.
     *
     * @param time the time, in milliseconds
     * @param order the order of actions at the same time
     * @param action the action
     */
    private record Event(double time, int order, Runnable action) implements Comparable<Event> {

        /**
         * Orders the events by time.
         *
         * @param other the other event
         * @return the result of the comparison
         */
        @Override
        public int compareTo(Event other) {
            var result = Double.compare(this.time, other.time);
            return result == 0 ? Integer.compare(this.order, other.order) : result;
        }
    }
}
