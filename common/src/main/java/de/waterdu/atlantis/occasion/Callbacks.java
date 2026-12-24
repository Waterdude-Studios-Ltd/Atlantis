package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Consumer;

/**
 * Runs steps that call the code of addons, so that a step that throws does not stop the steps after it.
 */
final class Callbacks {

    private Callbacks() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Runs each step in order, also if one of them throws. Then throws the first exception, which holds the later ones as
     * suppressed exceptions.
     *
     * @param steps the steps
     */
    static void runAll(Runnable... steps) {
        Callbacks.forEach(List.of(steps), Runnable::run);
    }

    /**
     * Runs the action for each item, also if it throws for one of them. Then throws the first exception, which holds the
     * later ones as suppressed exceptions.
     *
     * @param items the items
     * @param action the action
     * @param <T> the type of the items
     */
    static <T> void forEach(Iterable<T> items, Consumer<T> action) {
        Throwable failure = null;
        for (var item : items) {
            try {
                action.accept(item);
            } catch (RuntimeException | LinkageError e) {
                failure = Callbacks.join(failure, e);
            }
        }

        if (failure instanceof RuntimeException exception) {
            throw exception;
        }

        if (failure instanceof LinkageError error) {
            throw error;
        }
    }

    /**
     * Adds an exception to the first one.
     *
     * @param first the first exception, or {@code null} if there was none
     * @param next the next exception
     * @return the first exception
     */
    private static Throwable join(@Nullable Throwable first, Throwable next) {
        if (first == null) {
            return next;
        }

        if (first != next) {
            first.addSuppressed(next);
        }

        return first;
    }
}
