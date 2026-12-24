package de.waterdu.atlantis.network.internal.frame;

import de.waterdu.atlantis.network.internal.handshake.Handshake;
import net.minecraft.network.protocol.PacketFlow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link ReceiveRate}: the rate that the connections of a player share, what stays of it after they closed, and for
 * how long.
 */
class ReceiveRateTest {

    private final UUID player = UUID.randomUUID();

    /**
     * Forgets the rates that the test left.
     */
    @AfterEach
    void forget() {
        Handshake.onServerStopped();
    }

    /**
     * Checks that a used rate stays after its connection closed, that the next connection of the player goes on with it,
     * and that it is forgotten when its limits are full again.
     */
    @Test
    void aUsedRateStaysUntilItIsFull() {
        var first = this.connection();
        var rate = this.use(first);

        first.close();

        assertThat(ReceiveRate.knows(this.player)).isTrue();

        var second = this.connection();

        assertThat(ReceiveRate.of(second, this.player)).isSameAs(rate);

        second.close();
        ReceiveRate.expire(System.nanoTime());

        assertThat(ReceiveRate.knows(this.player)).isTrue();

        ReceiveRate.expire(ReceiveRateTest.whenFull());

        assertThat(ReceiveRate.knows(this.player)).isFalse();
    }

    /**
     * Checks that two connections of one account that are open at the same time share the rate that an earlier connection
     * used, so that the second one gets no new burst.
     */
    @Test
    void openConnectionsOfOneAccountShareTheRate() {
        var earlier = this.connection();
        var rate = this.use(earlier);
        earlier.close();

        var first = this.connection();
        var second = this.connection();

        assertThat(ReceiveRate.of(first, this.player)).isSameAs(rate);
        assertThat(ReceiveRate.of(second, this.player)).isSameAs(rate);
        assertThat(ReceiveRate.of(this.connection(), UUID.randomUUID())).isNotSameAs(rate);
    }

    /**
     * Checks that the item packets of a player have a limit of their own, that a new connection goes on with it, and that it
     * keeps the limits until it is full.
     */
    @Test
    void itemPacketsHaveALimitOfTheirOwn() {
        var first = this.connection();
        var items = ReceiveRate.itemsOf(first, this.player);
        items.run(0, System.nanoTime(), work -> {
            work.charge(TimeUnit.MILLISECONDS.toNanos(400));
            return null;
        });
        first.close();

        assertThat(items).isNotSameAs(ReceiveRate.workOf(this.connection(), this.player));
        assertThat(ReceiveRate.workOf(this.connection(), this.player).isFull(System.nanoTime())).isTrue();
        assertThat(ReceiveRate.itemsOf(this.connection(), this.player)).isSameAs(items);
        assertThat(items.isFull(System.nanoTime())).isFalse();
    }

    /**
     * Checks that the limit of the decode time is shared like the rate: two open connections of one account use the same one, a used
     * one stays after the last connection closed, and it is forgotten when it is full again.
     */
    @Test
    void theWorkLimitIsSharedToo() {
        var first = this.connection();
        var second = this.connection();
        var work = ReceiveRate.workOf(first, this.player);

        assertThat(ReceiveRate.workOf(second, this.player)).isSameAs(work);
        assertThat(ReceiveRate.workOf(this.connection(), UUID.randomUUID())).isNotSameAs(work);

        work.run(0, System.nanoTime(), decode -> {
            decode.charge(TimeUnit.MILLISECONDS.toNanos(40));
            return null;
        });
        first.close();
        second.close();
        ReceiveRate.expire(System.nanoTime());

        assertThat(ReceiveRate.workOf(this.connection(), this.player)).isSameAs(work);

        Handshake.onServerStopped();
        var third = this.connection();
        ReceiveRate.workOf(third, this.player).run(0, System.nanoTime(), decode -> {
            decode.charge(TimeUnit.MILLISECONDS.toNanos(40));
            return null;
        });
        third.close();

        assertThat(ReceiveRate.knows(this.player)).isTrue();

        ReceiveRate.expire(ReceiveRateTest.whenFull());

        assertThat(ReceiveRate.knows(this.player)).isFalse();
    }

    /**
     * Checks that the rate stays while one connection of the account is open, also when it is full, for each order in which
     * the connections close, and that nothing stays after the last one.
     */
    @Test
    void theRateStaysWhileAConnectionIsOpen() {
        for (var firstClosesFirst : new boolean[] {true, false}) {
            var first = this.connection();
            var second = this.connection();
            var rate = ReceiveRate.of(first, this.player);
            ReceiveRate.of(second, this.player);
            var closesFirst = firstClosesFirst ? first : second;
            var closesLast = firstClosesFirst ? second : first;

            closesFirst.close();
            ReceiveRate.expire(ReceiveRateTest.whenFull());

            assertThat(ReceiveRate.knows(this.player)).isTrue();
            assertThat(ReceiveRate.of(this.connection(), UUID.randomUUID())).isNotSameAs(rate);
            assertThat(ReceiveRate.of(closesLast, this.player)).isSameAs(rate);

            closesLast.close();
            ReceiveRate.expire(ReceiveRateTest.whenFull());

            assertThat(ReceiveRate.knows(this.player)).isFalse();
        }
    }

    /**
     * Checks that a connection that closes twice counts once, so that the rate of the other open connection stays.
     */
    @Test
    void aSecondCloseCountsOnce() {
        var first = this.connection();
        var second = this.connection();
        var rate = ReceiveRate.of(first, this.player);
        ReceiveRate.of(second, this.player);
        var attachment = first.attached(ReceiveRate.class);

        attachment.close();
        attachment.close();
        first.close();
        ReceiveRate.expire(ReceiveRateTest.whenFull());

        assertThat(ReceiveRate.knows(this.player)).isTrue();

        var third = this.connection();

        assertThat(ReceiveRate.of(third, this.player)).isSameAs(rate);

        second.close();
        third.close();
        ReceiveRate.expire(ReceiveRateTest.whenFull());

        assertThat(ReceiveRate.knows(this.player)).isFalse();
    }

    /**
     * Checks that a login that fails leaves nothing: a connection that used nothing, and a frame that comes after the
     * connection closed. A login that fails after it used the rate keeps the rate only until it is full.
     */
    @Test
    void aFailedLoginLeavesNothing() {
        var unused = this.connection();
        ReceiveRate.of(unused, this.player);
        unused.close();

        assertThat(ReceiveRate.knows(this.player)).isFalse();

        ReceiveRate.of(unused, this.player);

        assertThat(ReceiveRate.knows(this.player)).isFalse();

        var used = this.connection();
        var rate = this.use(used);
        used.close();

        assertThat(ReceiveRate.of(used, this.player)).isSameAs(rate);

        ReceiveRate.expire(ReceiveRateTest.whenFull());

        assertThat(ReceiveRate.knows(this.player)).isFalse();
    }

    /**
     * Checks that the stop of the server forgets every rate, and that a connection that closes after it brings none back.
     */
    @Test
    void theStopOfTheServerForgetsEveryRate() {
        var closed = this.connection();
        this.use(closed);
        closed.close();
        var other = UUID.randomUUID();
        var open = this.connection();
        ReceiveRate.of(open, other).acquire(FrameRate.RECEIVE_BYTE_BURST, System.nanoTime());

        Handshake.onServerStopped();

        assertThat(ReceiveRate.knows(this.player)).isFalse();

        open.close();

        assertThat(ReceiveRate.knows(other)).isFalse();
    }

    /**
     * Uses the whole byte burst of the player on a connection.
     *
     * @param connection the connection
     * @return the rate
     */
    private FrameRate use(ConnectionFrames connection) {
        var rate = ReceiveRate.of(connection, this.player);
        assertThat(rate.acquire(FrameRate.RECEIVE_BYTE_BURST, System.nanoTime())).isEqualTo(FrameRate.Result.PASS);
        return rate;
    }

    /**
     * @return the frame state of a new server connection
     */
    private ConnectionFrames connection() {
        return new ConnectionFrames(PacketFlow.SERVERBOUND);
    }

    /**
     * @return a time when each rate that is used now is full again
     */
    private static long whenFull() {
        return System.nanoTime() + Duration.ofSeconds(13).toNanos();
    }
}
