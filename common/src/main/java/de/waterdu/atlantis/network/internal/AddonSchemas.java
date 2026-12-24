package de.waterdu.atlantis.network.internal;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.AtlantisLogger.Severity;
import de.waterdu.atlantis.network.AddonMessage;
import de.waterdu.atlantis.network.internal.handshake.Hello;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonSource;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Gives the schema hash of each loaded addon that has messages or synced values. A server and a client compare these
 * hashes in the handshake: the messages and synced values of an addon go between them only when both have the addon
 * with the same hash.
 * <p>
 * The hash of an addon is {@link MessageSchema#hash} of one line for each message record that the scan of the addon
 * found ({@link AddonContainer#messageTypes()}): the message ID, a space, and the description of the record from
 * {@link MessageSchema#describe(Set, java.lang.reflect.Type)} with the class names of the generation; and of one line
 * for each synced value that {@link SyncedScan} found in the bytes of the generation: {@code synced}, its kind
 * ({@code per_player} or {@code global}), {@code <addon id>:<name>} and the description of its type, separated by
 * spaces. The lines are sorted, so the order of the declarations does not change the hash. An addon whose schema cannot
 * be hashed, for example because two of its message records have the same ID, a record or a synced value has a type
 * that is not supported, two declarations of one synced value differ, or its ID or version cannot be sent in the
 * handshake ({@link Hello}), has its messages and synced values off: it is not listed, and the error is logged once
 * for each generation of the addon. A declaration that the scan cannot read is logged once as a warning and left out of
 * the hash; it fails when it runs.
 * <p>
 * The client classes of an addon ({@link AddonContainer#clientClassNames()}) are not in the schema: the scan of the
 * synced values reads only {@link AddonContainer#sharedClassNames()}, and a message record that is a client class is
 * left out with a warning. A client has these classes and a dedicated server does not, so both sides compute the same
 * hash.
 * <p>
 * The hashes are computed once for each generation of an addon, when its container is in {@link Trident}. They come
 * from the bytes of the generation, not from code that runs, so they exist before the setup method of the addon
 * declares its synced values, and a declaration later on cannot change them: {@link #syncedValues(String)} gives the
 * declarations that the scan found, and {@code Synced} refuses any other. On a server Atlantis computes them on the
 * server thread when the server starts and after each addon change. {@link #current()} computes the hashes of a
 * generation that it has not seen yet on the calling thread, such as the thread that runs the setup methods, or the
 * client main thread.
 */
public final class AddonSchemas {

    private static final Object LOCK = new Object();

    private static volatile Snapshot snapshot = new Snapshot(Map.of(), Map.of());

    /**
     * Prevents instantiation.
     */
    private AddonSchemas() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gives the schema hash of each loaded addon that has at least one message type or synced value and whose messages
     * and synced values are on.
     *
     * @return the schema hashes by the ID of their addon
     */
    public static Map<String, Long> current() {
        var current = snapshot;
        if (!current.matches(Trident.addons())) {
            current = AddonSchemas.update();
        }
        return current.hashes();
    }

    /**
     * Gives the schema hash of a loaded addon.
     *
     * @param addonId the ID of the addon
     * @return the schema hash of the messages of the addon
     * @throws IllegalArgumentException if no addon with the ID is loaded, it has no messages, or its messages are off
     */
    public static long hash(String addonId) {
        var hash = AddonSchemas.current().get(addonId);
        if (hash == null) {
            throw new IllegalArgumentException("Addon " + addonId + " is not loaded, has no messages, or its messages are off");
        }
        return hash;
    }

    /**
     * Gives the IDs of the message records of a loaded addon whose messages are on.
     *
     * @param addonId the ID of the addon
     * @return the message IDs, or none if no addon with the ID is loaded, it has no messages, or its messages are off
     */
    public static Set<String> messageIds(String addonId) {
        var current = snapshot;
        if (!current.matches(Trident.addons())) {
            current = AddonSchemas.update();
        }

        var schema = current.schemas().get(addonId);
        return schema == null ? Set.of() : schema.ids();
    }

    /**
     * Gives the synced values that the scan found in the code of a loaded addon, as {@link SyncedScan} reads them.
     *
     * @param addonId the ID of the addon
     * @return the declarations by name, which are empty if the code declares none, or {@code null} if no addon with the
     *     ID is loaded or the scan of its code failed
     */
    public static @Nullable Map<String, SyncedScan.Declaration> syncedValues(String addonId) {
        var current = snapshot;
        if (!current.matches(Trident.addons())) {
            current = AddonSchemas.update();
        }

        var schema = current.schemas().get(addonId);
        return schema == null ? null : schema.synced();
    }

    /**
     * Gives the schema hash of one generation of an addon, for a change of the addon that must not change it. For the
     * loaded generation it is the hash of {@link #current()}. For another generation, such as the next generation of a
     * hotswap or a reload, it reads the message records and the types of the synced values from the source of the
     * generation, in a class loader of its own that it then drops, so no class of the generation is loaded for the
     * game, and it scans the bytes of the generation for its synced values.
     *
     * @param container the generation
     * @return the schema hash, or {@code null} if the generation has no message records and no synced values, or its
     *     messages and synced values are off
     */
    public static @Nullable Long hashOf(AddonContainer container) {
        return AddonSchemas.generation(container).hash();
    }

    /**
     * Gives the schema hash of one generation of an addon as {@link #hashOf(AddonContainer)} does, with the problems
     * of its messages and synced values. It logs nothing, because a generation that is not loaded can still be
     * refused. The problems of a loaded generation are logged when it loads.
     *
     * @param container the generation
     * @return the hash and the problems
     */
    public static Generation generation(AddonContainer container) {
        Schema schema;
        if (Trident.container(container.id()) == container) {
            var current = snapshot;
            schema = (current.matches(Trident.addons()) ? current : AddonSchemas.update()).schemas().get(container.id());
        } else {
            var source = container.source().snapshot();
            var loader = new GenerationLoader(container.classNames(), source, Trident.classLoader());
            schema = AddonSchemas.compute(container, name -> Class.forName(name, false, loader));
        }

        return schema == null ? new Generation(null, List.of()) : new Generation(schema.hash(), schema.problems().stream().map(Problem::message).toList());
    }

    /**
     * Computes the hashes of the generations of the loaded addons that are new since the last refresh, and forgets the
     * addons that are no longer loaded. Atlantis calls it when the server starts and after each addon change.
     */
    public static void refresh() {
        AddonSchemas.update();
    }

    /**
     * Brings the snapshot up to date with the loaded addons, as {@link #refresh()} says.
     *
     * @return the snapshot of the loaded addons
     */
    private static Snapshot update() {
        synchronized (LOCK) {
            var addons = Trident.addons();
            var current = snapshot;
            if (current.matches(addons)) {
                return current;
            }

            var schemas = new LinkedHashMap<String, Schema>();
            for (var container : addons) {
                var known = current.schemas().get(container.id());
                if (known != null && known.container() == container) {
                    schemas.put(container.id(), known);
                    continue;
                }

                var schema = AddonSchemas.compute(container, AddonSchemas::loadedClass);
                schema.problems().forEach(problem -> problem.log(container.id()));
                schemas.put(container.id(), schema);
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
     * Gives a loaded class of the addons without initializing it.
     *
     * @param name the binary name of the class
     * @return the class
     * @throws ClassNotFoundException if the class cannot be found
     */
    private static Class<?> loadedClass(String name) throws ClassNotFoundException {
        return Class.forName(name, false, Trident.classLoader());
    }

    /**
     * Computes the schema of one generation of an addon.
     *
     * @param container the generation of the addon
     * @param classes gives the classes of the generation
     * @return the schema with its problems, which are not logged. Its hash is {@code null} if the addon has no message
     *     records and no synced values, or its messages and synced values are off.
     */
    private static Schema compute(AddonContainer container, ClassSource classes) {
        var addonId = container.id();
        var classNames = container.sharedClassNames();
        var messageTypes = new TreeSet<String>();
        var problems = new ArrayList<Problem>();
        for (var name : container.messageTypes()) {
            if (container.clientClassNames().contains(name)) {
                problems.add(Problem.warning("Addon " + addonId + " has the message record " + name + " in a client class, so it is not in the schema of the addon and cannot be sent"));
            } else {
                messageTypes.add(name);
            }
        }

        Map<String, SyncedScan.Declaration> synced;
        try {
            var scan = SyncedScan.scan(container.source().snapshot()::classBytes, classNames);
            for (var skipped : scan.skipped()) {
                problems.add(Problem.warning("Addon " + addonId + " has a synced value that its schema does not have, so the declaration fails when it runs: " + skipped
                        + ". " + SyncedScan.RULE + "."));
            }

            synced = scan.declarations();
        } catch (SyncedScan.ScanException e) {
            problems.add(Problem.off(addonId, "the scan of its synced values failed: " + e.getMessage(), null));
            return new Schema(container, null, Set.of(), null, problems);
        } catch (RuntimeException e) {
            problems.add(Problem.off(addonId, "the scan of its synced values failed: " + e, e));
            return new Schema(container, null, Set.of(), null, problems);
        }

        if (messageTypes.isEmpty() && synced.isEmpty()) {
            return new Schema(container, null, Set.of(), synced, problems);
        }

        if (!Hello.isValidAddonId(addonId) || !Hello.isValidVersion(container.metadata().version())) {
            problems.add(Problem.off(addonId, "the handshake cannot send its ID or its version " + container.metadata().version() + ": each has at most "
                    + Hello.MAX_ID_LENGTH + " characters, and a version has only letters, digits, '.', '+', '-' and '_'", null));
            return new Schema(container, null, Set.of(), synced, problems);
        }

        var types = new HashMap<String, Class<?>>();
        var lines = new ArrayList<String>();
        try {
            for (var name : messageTypes) {
                var type = classes.load(name);
                if (!type.isRecord() || !AddonMessage.class.isAssignableFrom(type)) {
                    problems.add(Problem.off(addonId, "the scan found " + name + ", which is not a record that implements AddonMessage", null));
                    return new Schema(container, null, Set.of(), synced, problems);
                }

                var id = MessageSchema.id(addonId, type.asSubclass(AddonMessage.class));
                var other = types.putIfAbsent(id, type);
                if (other != null) {
                    problems.add(Problem.off(addonId, "the message records " + other.getName() + " and " + type.getName() + " both have the ID " + id, null));
                    return new Schema(container, null, Set.of(), synced, problems);
                }

                lines.add(id + " " + MessageSchema.describe(classNames, type));
            }

            for (var declaration : synced.values()) {
                var type = classes.load(declaration.type());
                lines.add("synced " + declaration.kind() + " " + addonId + ":" + declaration.name() + " " + MessageSchema.describe(classNames, type));
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            problems.add(Problem.off(addonId, "its message records or synced values cannot be read: " + e, e));
            return new Schema(container, null, Set.of(), synced, problems);
        }

        return new Schema(container, MessageSchema.hash(lines), Set.copyOf(types.keySet()), synced, problems);
    }

    /**
     * The schema hash of one generation of an addon and what is wrong with it.
     *
     * @param hash the schema hash, or {@code null} if the generation has no message records and no synced values, or
     *     its messages and synced values are off
     * @param problems the problems of its messages and synced values, each as a line for the log
     */
    public record Generation(@Nullable Long hash, List<String> problems) {}

    /**
     * A problem of the messages and synced values of a generation of an addon.
     *
     * @param severity the level of the log line
     * @param message what is wrong
     * @param error the error, or {@code null} if there is none
     */
    private record Problem(Severity severity, String message, @Nullable Throwable error) {

        /**
         * Makes the problem of a declaration that is left out.
         *
         * @param message what is wrong
         * @return the problem
         */
        static Problem warning(String message) {
            return new Problem(Severity.WARN, message, null);
        }

        /**
         * Makes the problem that the messages and synced values of an addon are off.
         *
         * @param addonId the ID of the addon
         * @param reason why they are off
         * @param error the error that turned them off, or {@code null} if there is none
         * @return the problem
         */
        static Problem off(String addonId, String reason, @Nullable Throwable error) {
            return new Problem(Severity.ERROR, "The messages and synced values of addon " + addonId + " are off, because " + reason, error);
        }

        /**
         * Logs the problem.
         *
         * @param addonId the ID of the addon
         */
        void log(String addonId) {
            if (this.error != null) {
                TridentLogger.logFor(addonId, this.severity, this.message, this.error);
            } else if (this.severity == Severity.ERROR) {
                TridentLogger.error("{}", this.message);
            } else {
                TridentLogger.warn("{}", this.message);
            }
        }
    }

    /**
     * Gives the classes of one generation of an addon.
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
     * The schema of one generation of an addon.
     *
     * @param container the generation of the addon
     * @param hash the schema hash, or {@code null} if the addon has no message records and no synced values, or its
     *     messages and synced values are off
     * @param ids the IDs of the message records, or none if the addon has no message records or its messages are off
     * @param synced the synced values that the scan found, by name, or {@code null} if the scan failed
     * @param problems what is wrong with the messages and synced values
     */
    private record Schema(AddonContainer container, @Nullable Long hash, Set<String> ids, @Nullable Map<String, SyncedScan.Declaration> synced, List<Problem> problems) {}

    /**
     * Defines the classes of one generation of an addon from its source, for {@link #hashOf(AddonContainer)}. It
     * defines a class of the addon itself, and asks its parent for every other class, such as a class of Minecraft or
     * of another addon.
     */
    private static final class GenerationLoader extends ClassLoader {

        static {
            ClassLoader.registerAsParallelCapable();
        }

        private final Set<String> classNames;
        private final AddonSource source;

        /**
         * Creates the loader.
         *
         * @param classNames the binary names of the classes of the generation
         * @param source the source of the generation
         * @param parent the loader of every other class
         */
        GenerationLoader(Set<String> classNames, AddonSource source, ClassLoader parent) {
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
     * The schemas of the loaded addons at one time.
     *
     * @param schemas the schemas by the ID of their addon, in load order
     * @param hashes the hashes of the addons whose messages are on, by the ID of their addon
     */
    private record Snapshot(Map<String, Schema> schemas, Map<String, Long> hashes) {

        /**
         * Makes a snapshot of schemas.
         *
         * @param schemas the schemas by the ID of their addon, in load order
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
         * Checks if this snapshot holds a schema of exactly the generations of the loaded addons.
         *
         * @param addons the loaded addons
         * @return {@code true} if no addon was added, replaced or removed since this snapshot
         */
        boolean matches(Collection<AddonContainer> addons) {
            if (addons.size() != this.schemas.size()) {
                return false;
            }

            for (var container : addons) {
                var schema = this.schemas.get(container.id());
                if (schema == null || schema.container() != container) {
                    return false;
                }
            }

            return true;
        }
    }
}
