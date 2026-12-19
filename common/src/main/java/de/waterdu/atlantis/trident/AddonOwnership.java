package de.waterdu.atlantis.trident;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Tells which addon owns a class, and which addon makes the current call. All addons share one class loader on Fabric,
 * so the owner comes from the class names that the scan of each addon found, not from the class loader.
 * Registries use {@link #callerAddon()} to attribute registrations to an addon, so that {@link AddonContext} can undo
 * them on teardown. A class name that more than one addon has, for example a library that two addons shade without
 * relocating it, belongs to no addon.
 */
public final class AddonOwnership {

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final String UNOWNED = "";
    private static final Map<String, Set<String>> OWNERS = new ConcurrentHashMap<>();
    private static final ThreadLocal<@Nullable String> CURRENT = new ThreadLocal<>();
    private static final AtomicLong GENERATION = new AtomicLong();

    private AddonOwnership() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Records the addon as an owner of the classes. It replaces the classes that the addon had before. Other addons
     * that have a class with the same name keep it.
     *
     * @param addonId the ID of the addon
     * @param classNames the binary names of the classes of the addon
     */
    public static void register(String addonId, Collection<String> classNames) {
        AddonOwnership.unregister(addonId);

        for (var name : classNames) {
            OWNERS.compute(name, (key, owners) -> {
                var updated = owners == null ? new HashSet<String>() : new HashSet<>(owners);
                updated.add(addonId);
                return Set.copyOf(updated);
            });
        }

        GENERATION.incrementAndGet();
    }

    /**
     * Removes the addon from the owners of all its classes. Other addons that have a class with the same name keep it.
     *
     * @param addonId the ID of the addon
     */
    public static void unregister(String addonId) {
        for (var name : List.copyOf(OWNERS.keySet())) {
            OWNERS.computeIfPresent(name, (key, owners) -> {
                if (!owners.contains(addonId)) {
                    return owners;
                }

                var updated = new HashSet<>(owners);
                updated.remove(addonId);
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
     * @return {@code true} if an addon owns at least one class
     */
    static boolean hasOwners() {
        return !OWNERS.isEmpty();
    }

    /**
     * @param addonId the ID of the addon
     * @return the binary names of the classes that the addon has, including names that other addons have too
     */
    public static Set<String> classesOf(String addonId) {
        var classes = new HashSet<String>();
        OWNERS.forEach((name, owners) -> {
            if (owners.contains(addonId)) {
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
     * Finds the addon that owns the class. Nested, anonymous, lambda and hidden classes belong to the addon of their
     * outermost class.
     *
     * @param clazz the class
     * @return the ID of the owning addon, or {@code null} if no addon owns the class
     */
    public static @Nullable String ownerOf(Class<?> clazz) {
        return AddonOwnership.ownerOf(clazz.getName());
    }

    /**
     * Finds the addon that owns the class with the name. Nested, anonymous, lambda and hidden classes belong to the
     * addon of their outermost class. A name that more than one addon has belongs to no addon.
     *
     * @param className the binary name of the class
     * @return the ID of the owning addon, or {@code null} if no addon or more than one addon has the class
     */
    public static @Nullable String ownerOf(String className) {
        if (OWNERS.isEmpty()) {
            return null;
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

        return owners != null && owners.size() == 1 ? owners.iterator().next() : null;
    }

    /**
     * Finds the addon that owns the class of the object.
     *
     * @param object the object, such as a listener lambda
     * @return the ID of the owning addon, or {@code null} if no addon owns the class
     */
    public static @Nullable String ownerOfObject(Object object) {
        return AddonOwnership.ownerOf(object.getClass());
    }

    /**
     * Finds the addon that makes the current call. An addon that {@link #runAs(String, Supplier)} sets for this thread
     * comes first, and inside {@link #runUnowned(Supplier)} there is none. Otherwise, this is the addon that owns the
     * first class on the stack that exactly one addon owns.
     *
     * @return the ID of the calling addon, or {@code null} if no addon is on the stack
     */
    public static @Nullable String callerAddon() {
        var current = CURRENT.get();
        if (current != null) {
            return current.equals(UNOWNED) ? null : current;
        }

        if (OWNERS.isEmpty()) {
            return null;
        }

        return WALKER.walk(frames -> frames
                .map(frame -> AddonOwnership.ownerOf(frame.getDeclaringClass()))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null)
        );
    }

    /**
     * Runs the task with the addon as the caller of this thread, so that all registrations that the task makes belong
     * to the addon, also those that Atlantis makes for it.
     *
     * @param addonId the ID of the addon
     * @param task the task to run
     * @param <T> the type of the result
     * @return the result of the task
     */
    public static <T> T runAs(String addonId, Supplier<T> task) {
        var previous = CURRENT.get();
        CURRENT.set(addonId);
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
     * Runs the task with no addon as the caller of this thread, so that the registrations that the task makes belong
     * to no addon, even if an addon is on the stack. Use it for registrations that Atlantis makes for itself while a
     * addon calls it.
     *
     * @param task the task to run
     * @param <T> the type of the result
     * @return the result of the task
     */
    public static <T> T runUnowned(Supplier<T> task) {
        return AddonOwnership.runAs(UNOWNED, task);
    }

    /**
     * Runs the task with no addon as the caller of this thread. See {@link #runUnowned(Supplier)}.
     *
     * @param task the task to run
     */
    public static void runUnowned(Runnable task) {
        AddonOwnership.runUnowned(() -> {
            task.run();
            return null;
        });
    }

    /**
     * Runs the task with the addon as the caller of this thread.
     *
     * @param addonId the ID of the addon
     * @param task the task to run
     */
    public static void runAs(String addonId, Runnable task) {
        AddonOwnership.runAs(addonId, () -> {
            task.run();
            return null;
        });
    }
}
