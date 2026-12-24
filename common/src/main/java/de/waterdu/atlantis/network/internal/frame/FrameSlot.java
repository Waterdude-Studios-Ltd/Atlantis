package de.waterdu.atlantis.network.internal.frame;

import net.minecraft.network.protocol.PacketFlow;
import org.jspecify.annotations.Nullable;

/**
 * Holds the {@link ConnectionFrames} of one connection. {@code MixinConnection} adds one slot to each connection. The
 * slot makes the state when it is first asked for, and drops it for good when the connection handles its
 * disconnection. After the drop it never makes a state again, so a late call cannot leave state on a closed connection.
 */
public final class FrameSlot {

    private @Nullable ConnectionFrames frames;
    private boolean dropped;

    /**
     * Gives the state, and makes it first if there is none.
     *
     * @param receiving the direction of the frames that the connection gets
     * @return the state, or {@code null} after the drop
     */
    public synchronized @Nullable ConnectionFrames get(PacketFlow receiving) {
        if (this.dropped) {
            return null;
        }

        if (this.frames == null) {
            this.frames = new ConnectionFrames(receiving);
        }

        return this.frames;
    }

    /**
     * Gives the state, if there is one.
     *
     * @return the state, or {@code null} if there is none or after the drop
     */
    public synchronized @Nullable ConnectionFrames peek() {
        return this.frames;
    }

    /**
     * Drops the state for good and closes it.
     */
    public void drop() {
        ConnectionFrames frames;
        synchronized (this) {
            if (this.dropped) {
                return;
            }

            this.dropped = true;
            frames = this.frames;
            this.frames = null;
        }

        if (frames != null) {
            frames.close();
        }
    }
}
