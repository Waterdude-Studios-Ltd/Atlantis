package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.trident.TineMetadata;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.network.FriendlyByteBuf;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The bodies of the {@link FrameKind#HELLO_REQUEST} and {@link FrameKind#HELLO} frames. They are sent in the
 * configuration phase, which has no registries, so they hold only plain types. Each body starts with the protocol
 * version and the Atlantis version, which every protocol version keeps. The rest of the body is read only when the
 * protocol version is {@link Network#PROTOCOL}. The layout of protocol 1:
 * <ol>
 *     <li>the protocol version (VarInt), at least {@code 1};</li>
 *     <li>the Atlantis version (string), a valid version;</li>
 *     <li>the number of Tines (VarInt), at most {@link #MAX_TINES};</li>
 *     <li>for each Tine, its ID (string), its version (string, only in {@link FrameKind#HELLO}) and the schema hash
 *     of its messages (long).</li>
 * </ol>
 * A valid version has 1 to {@link #MAX_VERSION_LENGTH} letters, digits, {@code .}, {@code +}, {@code -} and
 * {@code _}, as semantic versions do. A Tine ID is a valid Tine ID of at most {@link #MAX_ID_LENGTH} characters, and
 * occurs once. The reader refuses other strings, so no control character or line break of a client reaches the log or
 * {@link ClientInfo}. The writers leave out each Tine whose ID or version is not valid, so a write never fails;
 * {@link TineSchemas} turns the messages of such a Tine off.
 */
public final class Hello {

    /**
     * The largest number of Tines in one hello.
     */
    static final int MAX_TINES = 4096;

    /**
     * The longest Tine ID in a hello, in characters.
     */
    static final int MAX_ID_LENGTH = 64;

    /**
     * The longest version in a hello, in characters.
     */
    static final int MAX_VERSION_LENGTH = 64;

    private static final Pattern VERSION = Pattern.compile("[0-9A-Za-z.+_-]{1," + MAX_VERSION_LENGTH + "}");

    /**
     * Prevents instantiation.
     */
    private Hello() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks if a Tine ID can be in a hello.
     *
     * @param id the ID
     * @return {@code true} if the ID is a valid Tine ID of at most {@link #MAX_ID_LENGTH} characters
     */
    public static boolean isValidTineId(String id) {
        return id.length() <= MAX_ID_LENGTH && TineMetadata.isValidId(id);
    }

    /**
     * Checks if a version can be in a hello.
     *
     * @param version the version
     * @return {@code true} if the version has 1 to {@link #MAX_VERSION_LENGTH} letters, digits, {@code .}, {@code +},
     *     {@code -} and {@code _}
     */
    public static boolean isValidVersion(String version) {
        return VERSION.matcher(version).matches();
    }

    /**
     * The body of {@link FrameKind#HELLO_REQUEST}, which the server sends to the client.
     *
     * @param protocol the protocol version of the server
     * @param atlantisVersion the Atlantis version of the server
     * @param tines the schema hashes of the Tines of the server that have messages, by their ID. Empty if the
     *     protocol version is not {@link Network#PROTOCOL}.
     */
    public record Request(int protocol, String atlantisVersion, Map<String, Long> tines) {

        /**
         * Creates the body with an immutable copy of the Tines.
         *
         * @param protocol the protocol version of the server
         * @param atlantisVersion the Atlantis version of the server
         * @param tines the schema hashes of the Tines of the server, by their ID
         */
        public Request {
            tines = Map.copyOf(tines);
        }

        /**
         * Writes the body. It leaves out each Tine whose ID is not valid in a hello.
         *
         * @param buffer the buffer to write to
         */
        public void write(FriendlyByteBuf buffer) {
            var tines = new HashMap<String, Long>();
            this.tines.forEach((id, hash) -> {
                if (Hello.isValidTineId(id)) {
                    tines.put(id, hash);
                }
            });

            Hello.writeStart(buffer, this.protocol, this.atlantisVersion, tines.size());
            tines.forEach((id, hash) -> {
                buffer.writeUtf(id, MAX_ID_LENGTH);
                buffer.writeLong(hash);
            });
        }

        /**
         * Reads the body of a frame.
         *
         * @param frame the frame
         * @return the body
         * @throws BadFrameException if the body is not a valid hello request
         */
        public static Request read(FrameReader.Frame frame) {
            var protocol = Hello.readProtocol(frame);
            var atlantisVersion = Hello.readVersion(frame);
            if (protocol != Network.PROTOCOL) {
                return new Request(protocol, atlantisVersion, Map.of());
            }

            return new Request(protocol, atlantisVersion, Hello.readTines(frame, buffer -> buffer.readLong()));
        }
    }

    /**
     * The body of {@link FrameKind#HELLO}, which the client sends to the server.
     *
     * @param info the info of the client. Its Tines are empty if its protocol version is not {@link Network#PROTOCOL}.
     */
    public record Reply(ClientInfo info) {

        /**
         * Writes the body. It leaves out each Tine whose ID or version is not valid in a hello.
         *
         * @param buffer the buffer to write to
         */
        public void write(FriendlyByteBuf buffer) {
            var tines = new HashMap<String, ClientInfo.TineInfo>();
            this.info.tines().forEach((id, tine) -> {
                if (Hello.isValidTineId(id) && Hello.isValidVersion(tine.version())) {
                    tines.put(id, tine);
                }
            });

            Hello.writeStart(buffer, this.info.protocol(), this.info.atlantisVersion(), tines.size());
            tines.forEach((id, tine) -> {
                buffer.writeUtf(id, MAX_ID_LENGTH);
                buffer.writeUtf(tine.version(), MAX_VERSION_LENGTH);
                buffer.writeLong(tine.schemaHash());
            });
        }

        /**
         * Reads the body of a frame.
         *
         * @param frame the frame
         * @return the body
         * @throws BadFrameException if the body is not a valid hello
         */
        public static Reply read(FrameReader.Frame frame) {
            var protocol = Hello.readProtocol(frame);
            var atlantisVersion = Hello.readVersion(frame);
            if (protocol != Network.PROTOCOL) {
                return new Reply(new ClientInfo(atlantisVersion, protocol, Map.of()));
            }

            var tines = Hello.readTines(frame, buffer -> new ClientInfo.TineInfo(Hello.requireVersion(frame, buffer.readUtf(MAX_VERSION_LENGTH)), buffer.readLong()));
            return new Reply(new ClientInfo(atlantisVersion, protocol, tines));
        }
    }

    /**
     * Writes the start of a body: the protocol version, the Atlantis version and the number of Tines.
     *
     * @param buffer the buffer to write to
     * @param protocol the protocol version
     * @param atlantisVersion the Atlantis version
     * @param tines the number of Tines
     */
    private static void writeStart(FriendlyByteBuf buffer, int protocol, String atlantisVersion, int tines) {
        buffer.writeVarInt(protocol);
        buffer.writeUtf(atlantisVersion, MAX_VERSION_LENGTH);
        buffer.writeVarInt(tines);
    }

    /**
     * Reads the protocol version.
     *
     * @param frame the frame
     * @return the protocol version, at least {@code 1}
     * @throws BadFrameException if the read fails or the version is less than {@code 1}
     */
    private static int readProtocol(FrameReader.Frame frame) {
        int protocol = frame.read(FriendlyByteBuf::readVarInt);
        if (protocol < 1) {
            throw new BadFrameException("A " + frame.kind() + " frame has the protocol version " + protocol);
        }
        return protocol;
    }

    /**
     * Reads the Atlantis version.
     *
     * @param frame the frame
     * @return the Atlantis version, a valid version
     * @throws BadFrameException if the read fails or the version is not valid
     */
    private static String readVersion(FrameReader.Frame frame) {
        return Hello.requireVersion(frame, frame.read(buffer -> buffer.readUtf(MAX_VERSION_LENGTH)));
    }

    /**
     * Checks a version that a frame holds.
     *
     * @param frame the frame
     * @param version the version
     * @return the version
     * @throws BadFrameException if the version is not valid in a hello
     */
    private static String requireVersion(FrameReader.Frame frame, String version) {
        if (!Hello.isValidVersion(version)) {
            throw new BadFrameException("A " + frame.kind() + " frame has a version that is not valid");
        }
        return version;
    }

    /**
     * Reads the Tines, which end the body.
     *
     * @param frame the frame
     * @param value reads the value of one Tine after its ID
     * @param <T> the type of the value
     * @return the values by the ID of their Tine
     * @throws BadFrameException if the read fails, there are too many Tines, an ID or a version is not valid, an ID
     *     occurs twice, or bytes are left
     */
    private static <T> Map<String, T> readTines(FrameReader.Frame frame, Function<FriendlyByteBuf, T> value) {
        int count = frame.read(FriendlyByteBuf::readVarInt);
        if (count < 0 || count > MAX_TINES) {
            throw new BadFrameException("A " + frame.kind() + " frame has " + count + " Tines, not 0 to " + MAX_TINES);
        }

        var tines = new HashMap<String, T>();
        for (var i = 0; i < count; i++) {
            String id = frame.read(buffer -> buffer.readUtf(MAX_ID_LENGTH));
            if (!Hello.isValidTineId(id)) {
                throw new BadFrameException("A " + frame.kind() + " frame has a Tine ID that is not valid");
            }

            var tine = frame.read(value);
            if (tines.putIfAbsent(id, tine) != null) {
                throw new BadFrameException("A " + frame.kind() + " frame has the Tine " + id + " twice");
            }
        }

        frame.requireFullyRead();
        return tines;
    }
}
