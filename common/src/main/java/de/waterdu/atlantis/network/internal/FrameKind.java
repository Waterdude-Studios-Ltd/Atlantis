package de.waterdu.atlantis.network.internal;

import org.jspecify.annotations.Nullable;

/**
 * The kinds of {@link AtlantisFrame}. The first byte of each frame is the ID of its kind. The IDs are the wire format:
 * never change or reuse one.
 */
public enum FrameKind {

    /**
     * The server asks the client for its {@link #HELLO}.
     */
    HELLO_REQUEST(0),

    /**
     * The client tells the server its Atlantis version, its protocol version and its addons.
     */
    HELLO(1),

    /**
     * An addon message.
     */
    MESSAGE(2),

    /**
     * An addon request, which expects a {@link #REPLY}.
     */
    REQUEST(3),

    /**
     * The reply to a {@link #REQUEST}.
     */
    REPLY(4),

    /**
     * A change of synced values.
     */
    SYNC(5),

    /**
     * One part of a message that is too large for one frame. {@link FrameWriter} writes it and {@link PartAssembler}
     * joins the parts again.
     */
    PART(6);

    private static final FrameKind[] BY_ID = values();

    private final int id;

    /**
     * Creates a kind.
     *
     * @param id the ID of the kind on the wire
     */
    FrameKind(int id) {
        this.id = id;
    }

    /**
     * @return the ID of the kind on the wire, which fits in one byte
     */
    public int id() {
        return this.id;
    }

    /**
     * Finds the kind with an ID.
     *
     * @param id the ID from the wire
     * @return the kind, or {@code null} if no kind has the ID
     */
    public static @Nullable FrameKind byId(int id) {
        if (id < 0 || id >= BY_ID.length) {
            return null;
        }
        return BY_ID[id];
    }
}
