package de.waterdu.atlantis.network.internal;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.AtlantisLogger.Severity;
import de.waterdu.atlantis.network.TineMessage;
import de.waterdu.atlantis.trident.TineContainer;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;

/**
 * Gives the schema hash of each loaded Tine that has messages. A server and a client compare these hashes in the
 * handshake: the messages of a Tine go between them only when both have the Tine with the same hash.
 * <p>
 * The hash of a Tine is {@link MessageSchema#hash} of one line for each message record that the scan of the Tine
 * found ({@link TineContainer#messageTypes()}): the message ID, a space, and the description of the record from
 * {@link MessageSchema#describe(String, java.lang.reflect.Type)}. A Tine whose messages cannot be hashed, for example
 * because two of its message records have the same ID, a record has a type that is not supported, or its ID or
 * version cannot be sent in the handshake ({@link Hello}), has its messages off: it is not listed, and the error is
 * logged once for each generation of the Tine.
 * <p>
 * The hashes are computed once for each generation of a Tine, when its container is in {@link Trident}. On a server
 * Atlantis computes them on the server thread, which applies all Tine changes: when the server starts and after each
 * Tine change. {@link #current()} computes the hashes of a generation that it has not seen yet on the calling thread,
 * which on a client is the client main thread.
 */
public final class TineSchemas {

    private static final Object LOCK = new Object();

    private static volatile Snapshot snapshot = new Snapshot(Map.of(), Map.of());

    /**
     * Prevents instantiation.
     */
    private TineSchemas() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gives the schema hash of each loaded Tine that has at least one message type and whose messages are on.
     *
     * @return the schema hashes by the ID of their Tine
     */
    public static Map<String, Long> current() {
        var current = snapshot;
        if (!current.matches(Trident.tines())) {
            current = TineSchemas.update();
        }
        return current.hashes();
    }

    /**
     * Gives the schema hash of a loaded Tine.
     *
     * @param tineId the ID of the Tine
     * @return the schema hash of the messages of the Tine
     * @throws IllegalArgumentException if no Tine with the ID is loaded, it has no messages, or its messages are off
     */
    public static long hash(String tineId) {
        var hash = TineSchemas.current().get(tineId);
        if (hash == null) {
            throw new IllegalArgumentException("Tine " + tineId + " is not loaded, has no messages, or its messages are off");
        }
        return hash;
    }

    /**
     * Computes the hashes of the generations of the loaded Tines that are new since the last refresh, and forgets the
     * Tines that are no longer loaded. Atlantis calls it when the server starts and after each Tine change.
     */
    public static void refresh() {
        TineSchemas.update();
    }

    /**
     * Brings the snapshot up to date with the loaded Tines, as {@link #refresh()} says.
     *
     * @return the snapshot of the loaded Tines
     */
    private static Snapshot update() {
        synchronized (LOCK) {
            var tines = Trident.tines();
            var current = snapshot;
            if (current.matches(tines)) {
                return current;
            }

            var schemas = new LinkedHashMap<String, Schema>();
            for (var container : tines) {
                var known = current.schemas().get(container.id());
                schemas.put(container.id(), known != null && known.container() == container ? known : TineSchemas.compute(container));
            }

            var next = Snapshot.of(schemas);
            snapshot = next;
            return next;
        }
    }

    /**
     * Forgets all hashes.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        synchronized (LOCK) {
            snapshot = new Snapshot(Map.of(), Map.of());
        }
    }

    /**
     * Computes the schema of one generation of a Tine.
     *
     * @param container the generation of the Tine
     * @return the schema. Its hash is {@code null} if the Tine has no message records or its messages are off.
     */
    private static Schema compute(TineContainer container) {
        if (container.messageTypes().isEmpty()) {
            return new Schema(container, null);
        }

        var tineId = container.id();
        if (!Hello.isValidTineId(tineId) || !Hello.isValidVersion(container.metadata().version())) {
            TineSchemas.off(tineId, "the handshake cannot send its ID or its version " + container.metadata().version() + ": each has at most "
                    + Hello.MAX_ID_LENGTH + " characters, and a version has only letters, digits, '.', '+', '-' and '_'", null);
            return new Schema(container, null);
        }

        var types = new HashMap<String, Class<?>>();
        var lines = new ArrayList<String>();
        try {
            for (var name : new TreeSet<>(container.messageTypes())) {
                var type = Class.forName(name, false, Trident.classLoader());
                if (!type.isRecord() || !TineMessage.class.isAssignableFrom(type)) {
                    TineSchemas.off(tineId, "the scan found " + name + ", which is not a record that implements TineMessage", null);
                    return new Schema(container, null);
                }

                var id = MessageSchema.id(tineId, type.asSubclass(TineMessage.class));
                var other = types.putIfAbsent(id, type);
                if (other != null) {
                    TineSchemas.off(tineId, "the message records " + other.getName() + " and " + type.getName() + " both have the ID " + id, null);
                    return new Schema(container, null);
                }

                lines.add(id + " " + MessageSchema.describe(tineId, type));
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            TineSchemas.off(tineId, "its message records cannot be read: " + e, e);
            return new Schema(container, null);
        }

        return new Schema(container, MessageSchema.hash(lines));
    }

    /**
     * Logs that the messages of a Tine are off.
     *
     * @param tineId the ID of the Tine
     * @param reason why they are off
     * @param error the error that turned them off, or {@code null} if there is none
     */
    private static void off(String tineId, String reason, @Nullable Throwable error) {
        var message = "The messages of Tine " + tineId + " are off, because " + reason;
        if (error == null) {
            TridentLogger.error(message);
        } else {
            TridentLogger.logFor(tineId, Severity.ERROR, message, error);
        }
    }

    /**
     * The schema of one generation of a Tine.
     *
     * @param container the generation of the Tine
     * @param hash the schema hash, or {@code null} if the Tine has no message records or its messages are off
     */
    private record Schema(TineContainer container, @Nullable Long hash) {
    }

    /**
     * The schemas of the loaded Tines at one time.
     *
     * @param schemas the schemas by the ID of their Tine, in load order
     * @param hashes the hashes of the Tines whose messages are on, by the ID of their Tine
     */
    private record Snapshot(Map<String, Schema> schemas, Map<String, Long> hashes) {

        /**
         * Makes a snapshot of schemas.
         *
         * @param schemas the schemas by the ID of their Tine, in load order
         * @return the snapshot
         */
        static Snapshot of(Map<String, Schema> schemas) {
            var hashes = new LinkedHashMap<String, Long>();
            schemas.forEach((id, schema) -> {
                if (schema.hash() != null) {
                    hashes.put(id, schema.hash());
                }
            });
            return new Snapshot(Collections.unmodifiableMap(schemas), Collections.unmodifiableMap(hashes));
        }

        /**
         * Checks if this snapshot holds a schema of exactly the generations of the loaded Tines.
         *
         * @param tines the loaded Tines
         * @return {@code true} if no Tine was added, replaced or removed since this snapshot
         */
        boolean matches(Collection<TineContainer> tines) {
            if (tines.size() != this.schemas.size()) {
                return false;
            }

            for (var container : tines) {
                var schema = this.schemas.get(container.id());
                if (schema == null || schema.container() != container) {
                    return false;
                }
            }

            return true;
        }
    }
}
