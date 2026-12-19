package de.waterdu.atlantis.trident;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the class owners and the caller resolution of {@link AddonOwnership}.
 */
class AddonOwnershipTest {

    /**
     * Removes the owners that a test made.
     */
    @AfterEach
    void clearOwners() {
        AddonOwnership.clearForTesting();
    }

    /**
     * Checks that nested, anonymous, lambda and hidden class names belong to the addon of their outermost class.
     */
    @Test
    void nestedNamesBelongToTheOutermostClass() {
        AddonOwnership.register("addon_a", List.of("com.example.Main"));

        assertThat(AddonOwnership.ownerOf("com.example.Main")).isEqualTo("addon_a");
        assertThat(AddonOwnership.ownerOf("com.example.Main$Inner")).isEqualTo("addon_a");
        assertThat(AddonOwnership.ownerOf("com.example.Main$1")).isEqualTo("addon_a");
        assertThat(AddonOwnership.ownerOf("com.example.Main$$Lambda/0x0000000801001000")).isEqualTo("addon_a");
        assertThat(AddonOwnership.ownerOf("com.example.Other")).isNull();
        assertThat(AddonOwnership.ownerOf("com.example.MainOther")).isNull();
    }

    /**
     * Checks that a second registration replaces the classes of the addon, and that unregistration removes them.
     */
    @Test
    void registerReplacesAndUnregisterRemoves() {
        AddonOwnership.register("addon_a", List.of("com.example.Old"));
        AddonOwnership.register("addon_a", List.of("com.example.New"));

        assertThat(AddonOwnership.ownerOf("com.example.Old")).isNull();
        assertThat(AddonOwnership.classesOf("addon_a")).containsExactly("com.example.New");

        AddonOwnership.unregister("addon_a");

        assertThat(AddonOwnership.ownerOf("com.example.New")).isNull();
        assertThat(AddonOwnership.classesOf("addon_a")).isEmpty();
    }

    /**
     * Checks that {@link AddonOwnership#runAs(String, Supplier)} sets the caller for the task only, and that nested
     * calls restore the outer caller.
     */
    @Test
    void runAsSetsTheCallerForTheTask() {
        assertThat(AddonOwnership.callerAddon()).isNull();

        var inner = AddonOwnership.runAs("addon_outer", () -> {
            var nested = AddonOwnership.runAs("addon_inner", AddonOwnership::callerAddon);
            assertThat(AddonOwnership.callerAddon()).isEqualTo("addon_outer");
            return nested;
        });

        assertThat(inner).isEqualTo("addon_inner");
        assertThat(AddonOwnership.callerAddon()).isNull();
    }

    /**
     * Checks that the caller comes from the first class on the stack that an addon owns, when no addon is set with
     * {@code runAs}.
     */
    @Test
    void callerComesFromTheStack() {
        AddonOwnership.register("addon_stack", List.of(Caller.class.getName()));

        assertThat(Caller.call(AddonOwnership::callerAddon)).isEqualTo("addon_stack");
        assertThat(AddonOwnership.callerAddon()).isNull();
    }

    /**
     * Checks that a lambda that an addon class creates belongs to the addon of the outermost class.
     */
    @Test
    void lambdaOfAnAddonClassBelongsToTheAddon() {
        AddonOwnership.register("addon_lambda", List.of(AddonOwnershipTest.class.getName()));

        assertThat(AddonOwnership.ownerOfObject(Caller.lambda())).isEqualTo("addon_lambda");
        assertThat(AddonOwnership.ownerOfObject(new Object())).isNull();
    }

    /**
     * Stands for a class of an addon in the tests.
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
     * Checks that a class name that two addons have belongs to neither, and that each keeps it when the other is
     * unregistered.
     */
    @Test
    void aSharedClassNameBelongsToNoAddon() {
        AddonOwnership.register("first", List.of("shaded.Library", "first.Main"));
        AddonOwnership.register("second", List.of("shaded.Library", "second.Main"));

        assertThat(AddonOwnership.ownerOf("shaded.Library")).isNull();
        assertThat(AddonOwnership.ownerOf("first.Main")).isEqualTo("first");

        AddonOwnership.unregister("second");

        assertThat(AddonOwnership.ownerOf("shaded.Library")).isEqualTo("first");
        assertThat(AddonOwnership.classesOf("first")).containsExactlyInAnyOrder("shaded.Library", "first.Main");
    }

    /**
     * Checks that inside {@link AddonOwnership#runUnowned} there is no calling addon, even inside {@code runAs}.
     */
    @Test
    void runUnownedHasNoCaller() {
        var inside = AddonOwnership.runAs("first", () -> AddonOwnership.runUnowned(AddonOwnership::callerAddon));

        assertThat(inside).isNull();
        assertThat(AddonOwnership.runAs("first", AddonOwnership::callerAddon)).isEqualTo("first");
    }
}
