package de.waterdu.atlantis.trident;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Tells which Tine owns a class, and which Tine makes the current call. All Tines share one class loader on Fabric,
 * so the owner comes from the class names that the scan of each Tine found, not from the class loader.
 * Registries use {@link #callerTine()} to attribute registrations to a Tine, so that {@link TineContext} can undo
 * them on teardown. A class name that more than one Tine has, for example a library that two Tines shade without
 * relocating it, belongs to no Tine.
 */
public final class TineOwnership {

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final String UNOWNED = "";
    private static final Map<String, Set<String>> OWNERS = new ConcurrentHashMap<>();
    private static final ThreadLocal<@Nullable String> CURRENT = new ThreadLocal<>();
    private static final AtomicLong GENERATION = new AtomicLong();

    private TineOwnership() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Records the Tine as an owner of the classes. It replaces the classes that the Tine had before. Other Tines that
     * have a class with the same name keep it.
     *
     * @param tineId the ID of the Tine
     * @param classNames the binary names of the classes of the Tine
     */
    public static void register(String tineId, Collection<String> classNames) {
        TineOwnership.unregister(tineId);

        for (var name : classNames) {
            OWNERS.compute(name, (key, owners) -> {
                var updated = owners == null ? new HashSet<String>() : new HashSet<>(owners);
                updated.add(tineId);
                return Set.copyOf(updated);
            });
        }

        GENERATION.incrementAndGet();
    }

    /**
     * Removes the Tine from the owners of all its classes. Other Tines that have a class with the same name keep it.
     *
     * @param tineId the ID of the Tine
     */
    public static void unregister(String tineId) {
        for (var name : List.copyOf(OWNERS.keySet())) {
            OWNERS.computeIfPresent(name, (key, owners) -> {
                if (!owners.contains(tineId)) {
                    return owners;
                }

                var updated = new HashSet<>(owners);
                updated.remove(tineId);
                return updated.isEmpty() ? null : Set.copyOf(updated);
            });
        }

        GENERATION.incrementAndGet();
    }

    /**
     * Counts the changes to the owners. {@link #register(String, Collection)}, {@link #unregister(String)} and
     * {@link #clearForTesting()} increase it after they change the owners, so a value that was computed from the
     * owners is out of date when the count changed after it was read.
     *
     * @return the number of changes to the owners so far
     */
    static long generation() {
        return GENERATION.get();
    }

    /**
     * @return {@code true} if a Tine owns at least one class
     */
    static boolean hasOwners() {
        return !OWNERS.isEmpty();
    }

    /**
     * @param tineId the ID of the Tine
     * @return the binary names of the classes that the Tine has, including names that other Tines have too
     */
    public static Set<String> classesOf(String tineId) {
        var classes = new HashSet<String>();
        OWNERS.forEach((name, owners) -> {
            if (owners.contains(tineId)) {
                classes.add(name);
            }
        });
        return classes;
    }

    /**
     * Removes all owners. Use only in tests.
     */
    @VisibleForTesting
    public static void clearForTesting() {
        OWNERS.clear();
        CURRENT.remove();
        GENERATION.incrementAndGet();
    }

    /**
     * Finds the Tine that owns the class. Nested, anonymous, lambda and hidden classes belong to the Tine of their
     * outermost class.
     *
     * @param clazz the class
     * @return the ID of the owning Tine, or an empty optional if no Tine owns the class
     */
    public static Optional<String> ownerOf(Class<?> clazz) {
        return TineOwnership.ownerOf(clazz.getName());
    }

    /**
     * Finds the Tine that owns the class with the name. Nested, anonymous, lambda and hidden classes belong to the
     * Tine of their outermost class. A name that more than one Tine has belongs to no Tine.
     *
     * @param className the binary name of the class
     * @return the ID of the owning Tine, or an empty optional if no Tine or more than one Tine has the class
     */
    public static Optional<String> ownerOf(String className) {
        if (OWNERS.isEmpty()) {
            return Optional.empty();
        }

        var owners = OWNERS.get(className);
        if (owners == null) {
            var hidden = className.indexOf('/');
            var name = hidden < 0 ? className : className.substring(0, hidden);
            var nested = name.indexOf('$');
            if (nested > 0) {
                name = name.substring(0, nested);
            }

            owners = OWNERS.get(name);
        }

        return owners != null && owners.size() == 1 ? Optional.of(owners.iterator().next()) : Optional.empty();
    }

    /**
     * Finds the Tine that owns the class of the object.
     *
     * @param object the object, such as a listener lambda
     * @return the ID of the owning Tine, or an empty optional if no Tine owns the class
     */
    public static Optional<String> ownerOfObject(Object object) {
        return TineOwnership.ownerOf(object.getClass());
    }

    /**
     * Finds the Tine that makes the current call. A Tine that {@link #runAs(String, Supplier)} sets for this thread
     * comes first, and inside {@link #runUnowned(Supplier)} there is none. Otherwise, this is the Tine that owns the
     * first class on the stack that exactly one Tine owns.
     *
     * @return the ID of the calling Tine, or an empty optional if no Tine is on the stack
     */
    public static Optional<String> callerTine() {
        var current = CURRENT.get();
        if (current != null) {
            return current.equals(UNOWNED) ? Optional.empty() : Optional.of(current);
        }

        if (OWNERS.isEmpty()) {
            return Optional.empty();
        }

        return WALKER.walk(frames -> frames
                .map(frame -> TineOwnership.ownerOf(frame.getDeclaringClass()))
                .flatMap(Optional::stream)
                .findFirst());
    }

    /**
     * Runs the task with the Tine as the caller of this thread, so that all registrations that the task makes belong
     * to the Tine, also those that Atlantis makes for it.
     *
     * @param tineId the ID of the Tine
     * @param task the task to run
     * @param <T> the type of the result
     * @return the result of the task
     */
    public static <T> T runAs(String tineId, Supplier<T> task) {
        var previous = CURRENT.get();
        CURRENT.set(tineId);
        try {
            return task.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /**
     * Runs the task with no Tine as the caller of this thread, so that the registrations that the task makes belong
     * to no Tine, even if a Tine is on the stack. Use it for registrations that Atlantis makes for itself while a
     * Tine calls it.
     *
     * @param task the task to run
     * @param <T> the type of the result
     * @return the result of the task
     */
    public static <T> T runUnowned(Supplier<T> task) {
        return TineOwnership.runAs(UNOWNED, task);
    }

    /**
     * Runs the task with no Tine as the caller of this thread. See {@link #runUnowned(Supplier)}.
     *
     * @param task the task to run
     */
    public static void runUnowned(Runnable task) {
        TineOwnership.runUnowned(() -> {
            task.run();
            return null;
        });
    }

    /**
     * Runs the task with the Tine as the caller of this thread.
     *
     * @param tineId the ID of the Tine
     * @param task the task to run
     */
    public static void runAs(String tineId, Runnable task) {
        TineOwnership.runAs(tineId, () -> {
            task.run();
            return null;
        });
    }
}
