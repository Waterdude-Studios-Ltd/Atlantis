package de.waterdu.atlantis.trident;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Finds Tines that are still reachable after Trident tore them down. After a teardown, Trident gives the detector
 * weak references to the objects of the Tine that must become unreachable. A later check reports the references
 * that are still alive.
 * <p>
 * With the redefine strategy, Trident redefines the classes of a Tine in place and keeps its class loader. On a
 * stock JVM a class is only unloaded together with its class loader, so these classes never unload. For that
 * strategy, give no classes to {@link #watch(String, Collection, Object, Collection)}, and let the detector check
 * only the {@link TineContext} and the captured instances, such as listener lambdas. Give the classes only for the
 * discard strategy, where the class loader of the old generation must become unreachable.
 * <p>
 * Common holders of a leaked object are player data and {@code PlayerExt} storage, Caffeine caches keyed by Tine
 * objects, {@link ThreadLocal}s, Gson type adapters, Brigadier command lambdas in old dispatchers and scheduler tasks.
 */
public final class TineLeakDetector {

    /**
     * The number of seconds between a {@link #watch} call and its automatic check.
     */
    public static final long CHECK_DELAY_SECONDS = 5;

    private static final String HOLDERS = "player data, caches, thread locals, Gson adapters, command lambdas or scheduled tasks";
    private static final List<Watched> WATCHED = new CopyOnWriteArrayList<>();

    private TineLeakDetector() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Starts to watch the objects of a Tine that Trident tore down, and schedules an automatic check
     * {@value #CHECK_DELAY_SECONDS} seconds later on {@link Atlantis#THREAD_POOL}. The automatic check gives the JVM a
     * {@link System#gc()} hint, and logs a warning through {@link TridentLogger} if a reference is still alive.
     *
     * @param tineId the ID of the Tine
     * @param classes the classes of the Tine that must unload. Give an empty collection for the redefine strategy,
     *     because its classes never unload on a stock JVM.
     * @param context the {@link TineContext} of the torn down generation
     * @param captured the instances that registrations of the Tine held, such as listener lambdas
     */
    public static void watch(String tineId, Collection<Class<?>> classes, Object context, Collection<Object> captured) {
        var watched = new Watched(
                tineId,
                classes.stream().map(TineLeakDetector::reference).toList(),
                new Reference(context.getClass().getName(), new WeakReference<>(context)),
                captured.stream().map(TineLeakDetector::reference).toList()
        );
        WATCHED.add(watched);
        Atlantis.THREAD_POOL.schedule(() -> TineLeakDetector.checkLater(watched), CHECK_DELAY_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Starts to watch the objects of a Tine that Trident tore down with the redefine strategy. This is the same as
     * {@link #watch(String, Collection, Object, Collection)} with no classes.
     *
     * @param tineId the ID of the Tine
     * @param context the {@link TineContext} of the torn down generation
     * @param captured the instances that registrations of the Tine held, such as listener lambdas
     */
    public static void watch(String tineId, Object context, Collection<Object> captured) {
        TineLeakDetector.watch(tineId, List.of(), context, captured);
    }

    /**
     * Gives the JVM a {@link System#gc()} hint, then checks every watched Tine. Watched Tines whose references are
     * all cleared are forgotten.
     *
     * @return the report with a line for each Tine that is still reachable
     */
    public static Report check() {
        System.gc();
        var lines = new ArrayList<String>();
        var leaking = new ArrayList<String>();
        for (var watched : WATCHED) {
            var line = watched.describeLeak();
            if (line == null) {
                WATCHED.remove(watched);
            } else {
                lines.add(line);

                if (!leaking.contains(watched.tineId())) {
                    leaking.add(watched.tineId());
                }
            }
        }

        return new Report(leaking, lines);
    }

    /**
     * @return the number of torn down Tine generations that are still watched
     */
    public static int watchedCount() {
        return WATCHED.size();
    }

    /**
     * Forgets all watched Tines.
     */
    @VisibleForTesting
    public static void clearForTesting() {
        WATCHED.clear();
    }

    /**
     * Runs the automatic check of one watch call. It logs a warning if a reference is still alive, and forgets the
     * watch call if all references are cleared.
     *
     * @param watched the watched objects of the Tine
     */
    private static void checkLater(Watched watched) {
        if (!WATCHED.contains(watched)) {
            return;
        }

        System.gc();
        var line = watched.describeLeak();
        if (line == null) {
            WATCHED.remove(watched);
            TridentLogger.debug("Tine {} was released after teardown", watched.tineId());
        } else {
            TridentLogger.warn("{}. Something still holds it, such as {}. Run '/atlantis trident gc' to check again.", line, HOLDERS);
        }
    }

    /**
     * Makes a weak reference to the object, and keeps the name of its class.
     *
     * @param object the object
     * @return the reference
     */
    private static Reference reference(Object object) {
        var name = object instanceof Class<?> type ? type.getName() : object.getClass().getName();
        return new Reference(name, new WeakReference<>(object));
    }

    /**
     * Holds the result of {@link #check()}.
     *
     * @param leakingTines the IDs of the Tines that are still reachable
     * @param lines a line for each torn down generation that is still reachable
     */
    public record Report(List<String> leakingTines, List<String> lines) {

        /**
         * Creates the report with immutable copies of the lists.
         *
         * @param leakingTines the IDs of the Tines that are still reachable
         * @param lines a line for each torn down generation that is still reachable
         */
        public Report {
            leakingTines = List.copyOf(leakingTines);
            lines = List.copyOf(lines);
        }

        /**
         * @return {@code true} if no torn down Tine is still reachable
         */
        public boolean clean() {
            return this.leakingTines.isEmpty();
        }
    }

    /**
     * Holds a weak reference and the class name of its object.
     *
     * @param name the class name of the object, or the name of the class if the object is a class
     * @param reference the weak reference to the object
     */
    private record Reference(String name, WeakReference<Object> reference) {

        /**
         * @return {@code true} if the object is still reachable
         */
        boolean alive() {
            return this.reference.get() != null;
        }
    }

    /**
     * Holds the weak references of one torn down Tine generation.
     *
     * @param tineId the ID of the Tine
     * @param classes the classes of the Tine
     * @param context the {@link TineContext} of the generation
     * @param captured the instances that registrations of the Tine held
     */
    private record Watched(String tineId, List<Reference> classes, Reference context, List<Reference> captured) {

        /**
         * Describes the references that are still alive.
         *
         * @return a line that names the live references, or {@code null} if all references are cleared
         */
        @Nullable String describeLeak() {
            var parts = new ArrayList<String>();
            if (this.context.alive()) {
                parts.add("its context");
            }

            var liveClasses = this.classes.stream().filter(Reference::alive).map(Reference::name).toList();
            if (!liveClasses.isEmpty()) {
                parts.add(liveClasses.size() + " class(es) (" + TineLeakDetector.summarize(liveClasses) + ")");
            }

            var liveCaptured = this.captured.stream().filter(Reference::alive).map(Reference::name).toList();
            if (!liveCaptured.isEmpty()) {
                parts.add(liveCaptured.size() + " captured instance(s) (" + TineLeakDetector.summarize(liveCaptured) + ")");
            }

            if (parts.isEmpty()) {
                return null;
            }

            return "Tine " + this.tineId + " is still reachable after teardown: " + String.join(", ", parts);
        }
    }

    /**
     * Joins the first names and counts the rest.
     *
     * @param names the names
     * @return the first three distinct names, and the number of distinct names that are left out
     */
    private static String summarize(List<String> names) {
        var distinct = names.stream().distinct().toList();
        var shown = distinct.stream().limit(3).toList();
        var text = String.join(", ", shown);
        var rest = distinct.size() - shown.size();
        return rest > 0 ? text + " and " + rest + " more" : text;
    }
}
