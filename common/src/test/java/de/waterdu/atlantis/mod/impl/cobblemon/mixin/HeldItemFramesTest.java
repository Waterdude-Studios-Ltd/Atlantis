package de.waterdu.atlantis.mod.impl.cobblemon.mixin;

import org.junit.jupiter.api.Test;

import java.lang.StackWalker.StackFrame;
import java.util.Arrays;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests {@link HeldItemFrames} with the running methods of Cobblemon 1.8.3, the innermost first.
 */
class HeldItemFramesTest {

    private static final String EVENT = "com.cobblemon.mod.common.api.reactive.SimpleObservable#emit";
    private static final String CHANGE = "com.cobblemon.mod.common.pokemon.Pokemon#swapHeldItem";
    private static final String CHANGE_DEFAULT = "com.cobblemon.mod.common.pokemon.Pokemon#swapHeldItem$default";
    private static final String COSMETIC_CHANGE = "com.cobblemon.mod.common.pokemon.Pokemon#swapCosmeticItem";
    private static final String REMOVE = "com.cobblemon.mod.common.pokemon.Pokemon#removeHeldItem";
    private static final String HANDLER = "com.cobblemon.mod.common.entity.pokemon.PokemonEntity#wrapOperation$atlantis$endRefusedOffer";
    private static final String SWAP = "de.waterdu.atlantis.mod.impl.cobblemon.event.CobblemonHeldItems#swap";
    private static final String OFFER = "com.cobblemon.mod.common.entity.pokemon.PokemonEntity#offerItem";
    private static final String PICK_UP = "com.cobblemon.mod.common.entity.pokemon.ai.tasks.PickUpItemTask#create$lambda$0$0$0";
    private static final String LISTENER = "example.Listener#handle";

    /**
     * Checks that the event of the change itself is told from the event of a change that a listener makes meanwhile.
     */
    @Test
    void onlyTheOutermostChangeBelongsToTheCall() {
        assertTrue(HeldItemFrames.isOutermostChange(HeldItemFramesTest.frames(EVENT, CHANGE, HANDLER, SWAP, HANDLER, OFFER)));
        assertTrue(HeldItemFrames.isOutermostChange(HeldItemFramesTest.frames(EVENT, COSMETIC_CHANGE, HANDLER, SWAP, HANDLER, OFFER)));
        assertTrue(HeldItemFrames.isOutermostChange(HeldItemFramesTest.frames(EVENT, CHANGE, CHANGE_DEFAULT, SWAP, PICK_UP)));
        assertFalse(HeldItemFrames.isOutermostChange(HeldItemFramesTest.frames(EVENT, CHANGE, CHANGE_DEFAULT, REMOVE, LISTENER, EVENT, CHANGE, HANDLER, SWAP, HANDLER, OFFER)));
    }

    /**
     * Checks that a change that comes from the code of Cobblemon itself gives the mixin that should have changed it.
     */
    @Test
    void aDirectCallBypassesTheMixin() {
        assertEquals("MixinPokemonEntity", HeldItemFrames.bypassedMixin(HeldItemFramesTest.frames(EVENT, CHANGE, OFFER)));
        assertEquals("MixinPokemonEntity", HeldItemFrames.bypassedMixin(HeldItemFramesTest.frames(EVENT, COSMETIC_CHANGE, OFFER)));
        assertEquals("MixinPickUpItemTask", HeldItemFrames.bypassedMixin(HeldItemFramesTest.frames(EVENT, CHANGE, CHANGE_DEFAULT, PICK_UP)));
    }

    /**
     * Checks that a working mixin, another caller, and a change by a listener during an offer give no mixin.
     */
    @Test
    void otherChangesBypassNoMixin() {
        assertNull(HeldItemFrames.bypassedMixin(HeldItemFramesTest.frames(EVENT, CHANGE, HANDLER, SWAP, HANDLER, OFFER)));
        assertNull(HeldItemFrames.bypassedMixin(HeldItemFramesTest.frames(EVENT, CHANGE, LISTENER)));
        assertNull(HeldItemFrames.bypassedMixin(HeldItemFramesTest.frames(EVENT, CHANGE, LISTENER, EVENT, CHANGE, HANDLER, SWAP, HANDLER, OFFER)));
        assertNull(HeldItemFrames.bypassedMixin(HeldItemFramesTest.frames(EVENT)));
    }

    /**
     * Makes frames for running methods.
     *
     * @param methods the methods, each as the class and the name with {@code #} between them
     * @return the frames
     */
    private static Stream<StackFrame> frames(String... methods) {
        return Arrays.stream(methods).map(method -> method.split("#")).map(parts -> new Frame(parts[0], parts[1]));
    }

    /**
     * A running method.
     *
     * @param getClassName the name of the class
     * @param getMethodName the name of the method
     */
    private record Frame(String getClassName, String getMethodName) implements StackFrame {

        /**
         * @return nothing, because the tested code needs only the names
         */
        @Override
        public Class<?> getDeclaringClass() {
            throw new UnsupportedOperationException();
        }

        /**
         * @return {@code 0}
         */
        @Override
        public int getByteCodeIndex() {
            return 0;
        }

        /**
         * @return {@code null}
         */
        @Override
        public String getFileName() {
            return null;
        }

        /**
         * @return {@code 0}
         */
        @Override
        public int getLineNumber() {
            return 0;
        }

        /**
         * @return {@code false}
         */
        @Override
        public boolean isNativeMethod() {
            return false;
        }

        /**
         * @return nothing, because the tested code needs only the names
         */
        @Override
        public StackTraceElement toStackTraceElement() {
            throw new UnsupportedOperationException();
        }
    }
}
