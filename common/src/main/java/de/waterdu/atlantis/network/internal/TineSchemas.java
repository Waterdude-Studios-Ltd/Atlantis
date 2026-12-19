package de.waterdu.atlantis.network.internal;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.AtlantisLogger.Severity;
import de.waterdu.atlantis.network.TineMessage;
import de.waterdu.atlantis.trident.TineContainer;
import de.waterdu.atlantis.trident.TineSource;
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
import java.util.Set;
import java.util.TreeSet;

/**
 * Gives the schema hash of each loaded Tine that has messages or synced values. A server and a client compare these
 * hashes in the handshake: the messages and synced values of a Tine go between them only when both have the Tine with
 * the same hash.
 * <p>
 * The hash of a Tine is {@link MessageSchema#hash} of one line for each message record that the scan of the Tine
 * found ({@link TineContainer#messageTypes()}): the message ID, a space, and the description of the record from
 * {@link MessageSchema#describe(Set, java.lang.reflect.Type)} with the class names of the generation; and of one line
 * for each synced value that {@link SyncedScan} found in the bytes of the generation: {@code synced}, its kind
 * ({@code per_player} or {@code global}), {@code <tine id>:<name>} and the description of its type, separated by
 * spaces. The lines are sorted, so the order of the declarations does not change the hash. A Tine whose schema cannot
 * be hashed, for example because two of its message records have the same ID, a record or a synced value has a type
 * that is not supported, a synced value cannot be read by the scan, or its ID or version cannot be sent in the
 * handshake ({@link Hello}), has its messages and synced values off: it is not listed, and the error is logged once
 * for each generation of the Tine.
 * <p>
 * The hashes are computed once for each generation of a Tine, when its container is in {@link Trident}. They come from
 * the bytes of the generation, not from code that runs, so they exist before the barb of the Tine declares its synced
 * values, and a declaration later on cannot change them: {@link #syncedValues(String)} gives the declarations that
 * the scan found, and {@code Synced} refuses any other. On a server Atlantis computes them on the server thread when
 * the server starts and after each Tine change. {@link #current()} computes the hashes of a generation that it has not
 * seen yet on the calling thread, such as the thread that runs the barbs, or the client main thread.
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
     * Gives the schema hash of each loaded Tine that has at least one message type or synced value and whose messages
     * and synced values are on.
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
     * Gives the IDs of the message records of a loaded Tine whose messages are on.
     *
     * @param tineId the ID of the Tine
     * @return the message IDs, or none if no Tine with the ID is loaded, it has no messages, or its messages are off
     */
    public static Set<String> messageIds(String tineId) {
        var current = snapshot;
        if (!current.matches(Trident.tines())) {
            current = TineSchemas.update();
        }

        var schema = current.schemas().get(tineId);
        return schema == null ? Set.of() : schema.ids();
    }

    /**
     * Gives the synced values that the scan found in the code of a loaded Tine, as {@link SyncedScan} reads them.
     *
     * @param tineId the ID of the Tine
     * @return the declarations by name, which are empty if the code declares none, or {@code null} if no Tine with the
     *     ID is loaded or the scan of its code failed
     */
    public static @Nullable Map<String, SyncedScan.Declaration> syncedValues(String tineId) {
        var current = snapshot;
        if (!current.matches(Trident.tines())) {
            current = TineSchemas.update();
        }

        var schema = current.schemas().get(tineId);
        return schema == null ? null : schema.synced();
    }

    /**
     * Gives the schema hash of one generation of a Tine, for a change of the Tine that must not change it. For the
     * loaded generation it is the hash of {@link #current()}. For another generation, such as the next generation of a
     * hotswap or a reload, it reads the message records and the types of the synced values from the source of the
     * generation, in a class loader of its own that it then drops, so no class of the generation is loaded for the
     * game, and it scans the bytes of the generation for its synced values.
     *
     * @param container the generation
     * @return the schema hash, or {@code null} if the generation has no message records and no synced values, or its
     *     messages and synced values are off
     */
    public static @Nullable Long hashOf(TineContainer container) {
        if (Trident.container(container.id()) == container) {
            return TineSchemas.current().get(container.id());
        }

        var source = container.source().snapshot();
        var loader = new GenerationLoader(container.classNames(), source, Trident.classLoader());
        return TineSchemas.compute(container, name -> Class.forName(name, false, loader)).hash();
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
                schemas.put(container.id(), known != null && known.container() == container ? known : TineSchemas.compute(container, TineSchemas::loadedClass));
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
     * Gives a loaded class of the Tines without initializing it.
     *
     * @param name the binary name of the class
     * @return the class
     * @throws ClassNotFoundException if the class cannot be found
     */
    private static Class<?> loadedClass(String name) throws ClassNotFoundException {
        return Class.forName(name, false, Trident.classLoader());
    }

    /**
     * Computes the schema of one generation of a Tine.
     *
     * @param container the generation of the Tine
     * @param classes gives the classes of the generation
     * @return the schema. Its hash is {@code null} if the Tine has no message records and no synced values, or its
     *     messages and synced values are off.
     */
    private static Schema compute(TineContainer container, ClassSource classes) {
        var tineId = container.id();
        Map<String, SyncedScan.Declaration> synced;
        try {
            synced = SyncedScan.scan(container.source().snapshot(), container.classNames());
        } catch (RuntimeException e) {
            TineSchemas.off(tineId, "the scan of its synced values failed: " + e.getMessage(), null);
            return new Schema(container, null, Set.of(), null);
        }

        if (container.messageTypes().isEmpty() && synced.isEmpty()) {
            return new Schema(container, null, Set.of(), synced);
        }

        if (!Hello.isValidTineId(tineId) || !Hello.isValidVersion(container.metadata().version())) {
            TineSchemas.off(tineId, "the handshake cannot send its ID or its version " + container.metadata().version() + ": each has at most "
                    + Hello.MAX_ID_LENGTH + " characters, and a version has only letters, digits, '.', '+', '-' and '_'", null);
            return new Schema(container, null, Set.of(), synced);
        }

        var types = new HashMap<String, Class<?>>();
        var lines = new ArrayList<String>();
        try {
            for (var name : new TreeSet<>(container.messageTypes())) {
                var type = classes.load(name);
                if (!type.isRecord() || !TineMessage.class.isAssignableFrom(type)) {
                    TineSchemas.off(tineId, "the scan found " + name + ", which is not a record that implements TineMessage", null);
                    return new Schema(container, null, Set.of(), synced);
                }

                var id = MessageSchema.id(tineId, type.asSubclass(TineMessage.class));
                var other = types.putIfAbsent(id, type);
                if (other != null) {
                    TineSchemas.off(tineId, "the message records " + other.getName() + " and " + type.getName() + " both have the ID " + id, null);
                    return new Schema(container, null, Set.of(), synced);
                }

                lines.add(id + " " + MessageSchema.describe(container.classNames(), type));
            }

            for (var declaration : synced.values()) {
                var type = classes.load(declaration.type());
                lines.add("synced " + declaration.kind() + " " + tineId + ":" + declaration.name() + " " + MessageSchema.describe(container.classNames(), type));
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            TineSchemas.off(tineId, "its message records or synced values cannot be read: " + e, e);
            return new Schema(container, null, Set.of(), synced);
        }

        return new Schema(container, MessageSchema.hash(lines), Set.copyOf(types.keySet()), synced);
    }

    /**
     * Logs that the messages and synced values of a Tine are off.
     *
     * @param tineId the ID of the Tine
     * @param reason why they are off
     * @param error the error that turned them off, or {@code null} if there is none
     */
    private static void off(String tineId, String reason, @Nullable Throwable error) {
        var message = "The messages and synced values of Tine " + tineId + " are off, because " + reason;
        if (error == null) {
            TridentLogger.error(message);
        } else {
            TridentLogger.logFor(tineId, Severity.ERROR, message, error);
        }
    }

    /**
     * Gives the classes of one generation of a Tine.
     */
    @FunctionalInterface
    private interface ClassSource {

        /**
         * Gives a class of the generation without initializing it.
         *
         * @param name the binary name of the class
         * @return the class
         * @throws ClassNotFoundException if the class cannot be found
         */
        Class<?> load(String name) throws ClassNotFoundException;
    }

    /**
     * The schema of one generation of a Tine.
     *
     * @param container the generation of the Tine
     * @param hash the schema hash, or {@code null} if the Tine has no message records and no synced values, or its
     *     messages and synced values are off
     * @param ids the IDs of the message records, or none if the Tine has no message records or its messages are off
     * @param synced the synced values that the scan found, by name, or {@code null} if the scan failed
     */
    private record Schema(TineContainer container, @Nullable Long hash, Set<String> ids, @Nullable Map<String, SyncedScan.Declaration> synced) {
    }

    /**
     * Defines the classes of one generation of a Tine from its source, for {@link #hashOf(TineContainer)}. It defines
     * a class of the Tine itself, and asks its parent for every other class, such as a class of Minecraft or of
     * another Tine.
     */
    private static final class GenerationLoader extends ClassLoader {

        static {
            ClassLoader.registerAsParallelCapable();
        }

        private final Set<String> classNames;
        private final TineSource source;

        /**
         * Creates the loader.
         *
         * @param classNames the binary names of the classes of the generation
         * @param source the source of the generation
         * @param parent the loader of every other class
         */
        GenerationLoader(Set<String> classNames, TineSource source, ClassLoader parent) {
            super("atlantis-schema", parent);
            this.classNames = classNames;
            this.source = source;
        }

        /**
         * Defines a class of the generation from its bytes, or asks the parent for another class.
         *
         * @param name the binary name of the class
         * @param resolve {@code true} to link the class
         * @return the class
         * @throws ClassNotFoundException if the class cannot be found
         */
        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!this.classNames.contains(name)) {
                return super.loadClass(name, resolve);
            }

            synchronized (this.getClassLoadingLock(name)) {
                var loaded = this.findLoadedClass(name);
                if (loaded != null) {
                    return loaded;
                }

                var bytes = this.source.classBytes(name);
                if (bytes == null) {
                    throw new ClassNotFoundException(name);
                }

                return this.defineClass(name, bytes, 0, bytes.length);
            }
        }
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
