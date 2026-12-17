package de.waterdu.atlantis.trident;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the class owners and the caller resolution of {@link TineOwnership}.
 */
class TineOwnershipTest {

    /**
     * Removes the owners that a test made.
     */
    @AfterEach
    void clearOwners() {
        TineOwnership.clearForTesting();
    }

    /**
     * Checks that nested, anonymous, lambda and hidden class names belong to the Tine of their outermost class.
     */
    @Test
    void nestedNamesBelongToTheOutermostClass() {
        TineOwnership.register("tine_a", List.of("com.example.Main"));

        assertThat(TineOwnership.ownerOf("com.example.Main")).isEqualTo("tine_a");
        assertThat(TineOwnership.ownerOf("com.example.Main$Inner")).isEqualTo("tine_a");
        assertThat(TineOwnership.ownerOf("com.example.Main$1")).isEqualTo("tine_a");
        assertThat(TineOwnership.ownerOf("com.example.Main$$Lambda/0x0000000801001000")).isEqualTo("tine_a");
        assertThat(TineOwnership.ownerOf("com.example.Other")).isNull();
        assertThat(TineOwnership.ownerOf("com.example.MainOther")).isNull();
    }

    /**
     * Checks that a second registration replaces the classes of the Tine, and that unregistration removes them.
     */
    @Test
    void registerReplacesAndUnregisterRemoves() {
        TineOwnership.register("tine_a", List.of("com.example.Old"));
        TineOwnership.register("tine_a", List.of("com.example.New"));

        assertThat(TineOwnership.ownerOf("com.example.Old")).isNull();
        assertThat(TineOwnership.classesOf("tine_a")).containsExactly("com.example.New");

        TineOwnership.unregister("tine_a");

        assertThat(TineOwnership.ownerOf("com.example.New")).isNull();
        assertThat(TineOwnership.classesOf("tine_a")).isEmpty();
    }

    /**
     * Checks that {@link TineOwnership#runAs(String, Supplier)} sets the caller for the task only, and that nested
     * calls restore the outer caller.
     */
    @Test
    void runAsSetsTheCallerForTheTask() {
        assertThat(TineOwnership.callerTine()).isNull();

        var inner = TineOwnership.runAs("tine_outer", () -> {
            var nested = TineOwnership.runAs("tine_inner", TineOwnership::callerTine);
            assertThat(TineOwnership.callerTine()).isEqualTo("tine_outer");
            return nested;
        });

        assertThat(inner).isEqualTo("tine_inner");
        assertThat(TineOwnership.callerTine()).isNull();
    }

    /**
     * Checks that the caller comes from the first class on the stack that a Tine owns, when no Tine is set with
     * {@code runAs}.
     */
    @Test
    void callerComesFromTheStack() {
        TineOwnership.register("tine_stack", List.of(Caller.class.getName()));

        assertThat(Caller.call(TineOwnership::callerTine)).isEqualTo("tine_stack");
        assertThat(TineOwnership.callerTine()).isNull();
    }

    /**
     * Checks that a lambda that a Tine class creates belongs to the Tine of the outermost class.
     */
    @Test
    void lambdaOfATineClassBelongsToTheTine() {
        TineOwnership.register("tine_lambda", List.of(TineOwnershipTest.class.getName()));

        assertThat(TineOwnership.ownerOfObject(Caller.lambda())).isEqualTo("tine_lambda");
        assertThat(TineOwnership.ownerOfObject(new Object())).isNull();
    }

    /**
     * Stands for a class of a Tine in the tests.
     */
    private static final class Caller {

        /**
         * Creates no instance.
         */
        private Caller() {}

        /**
         * Runs the task from this class, so that this class is on the stack.
         *
         * @param task the task
         * @return the result of the task
         */
        private static @Nullable String call(Supplier<@Nullable String> task) {
            return task.get();
        }

        /**
         * @return a lambda that this class creates
         */
        private static Runnable lambda() {
            return () -> {};
        }
    }

    /**
     * Checks that a class name that two Tines have belongs to neither, and that each keeps it when the other is
     * unregistered.
     */
    @Test
    void aSharedClassNameBelongsToNoTine() {
        TineOwnership.register("first", List.of("shaded.Library", "first.Main"));
        TineOwnership.register("second", List.of("shaded.Library", "second.Main"));

        assertThat(TineOwnership.ownerOf("shaded.Library")).isNull();
        assertThat(TineOwnership.ownerOf("first.Main")).isEqualTo("first");

        TineOwnership.unregister("second");

        assertThat(TineOwnership.ownerOf("shaded.Library")).isEqualTo("first");
        assertThat(TineOwnership.classesOf("first")).containsExactlyInAnyOrder("shaded.Library", "first.Main");
    }

    /**
     * Checks that inside {@link TineOwnership#runUnowned} there is no calling Tine, even inside {@code runAs}.
     */
    @Test
    void runUnownedHasNoCaller() {
        var inside = TineOwnership.runAs("first", () -> TineOwnership.runUnowned(TineOwnership::callerTine));

        assertThat(inside).isNull();
        assertThat(TineOwnership.runAs("first", TineOwnership::callerTine)).isEqualTo("first");
    }
}
