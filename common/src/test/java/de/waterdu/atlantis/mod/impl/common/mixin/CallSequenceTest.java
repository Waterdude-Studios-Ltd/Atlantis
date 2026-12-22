package de.waterdu.atlantis.mod.impl.common.mixin;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests {@link CallSequence} with the bytecode of a small class.
 */
class CallSequenceTest {

    private static final String METHOD = "move(Ljava/util/List;)V";
    private static final Set<String> WATCHED = Set.of("add", "clear", "remove");
    private static final String ADD = "Ljava/util/List;add(Ljava/lang/Object;)Z";
    private static final String CLEAR = "Ljava/util/List;clear()V";

    /**
     * Checks that the calls of the method match, and that a call with another name does not count.
     */
    @Test
    void theExpectedCallsMatch() throws IOException {
        assertTrue(CallSequence.matches(CallSequenceTest.read(), METHOD, WATCHED, List.of(CLEAR, ADD, ADD)));
    }

    /**
     * Checks that a missing, an additional, a moved and a changed call each make the check fail.
     */
    @Test
    void otherCallsDoNotMatch() throws IOException {
        var type = CallSequenceTest.read();
        assertFalse(CallSequence.matches(type, METHOD, WATCHED, List.of(CLEAR, ADD)));
        assertFalse(CallSequence.matches(type, METHOD, WATCHED, List.of(CLEAR, ADD, ADD, CLEAR)));
        assertFalse(CallSequence.matches(type, METHOD, WATCHED, List.of(ADD, CLEAR, ADD)));
        assertFalse(CallSequence.matches(type, METHOD, WATCHED, List.of(CLEAR, ADD, "Ljava/util/Set;add(Ljava/lang/Object;)Z")));
    }

    /**
     * Checks that a method that does not exist, or that has other parameters, does not match.
     */
    @Test
    void anotherMethodDoesNotMatch() throws IOException {
        var type = CallSequenceTest.read();
        assertFalse(CallSequence.matches(type, "move(Ljava/util/Collection;)V", WATCHED, List.of(CLEAR, ADD, ADD)));
        assertFalse(CallSequence.matches(type, "gone()V", WATCHED, List.of()));
    }

    /**
     * Reads the bytecode of {@link Mover}.
     *
     * @return the class
     */
    private static ClassNode read() throws IOException {
        var node = new ClassNode();
        new ClassReader(Mover.class.getName()).accept(node, 0);
        return node;
    }

    /**
     * The class whose calls the tests check.
     */
    static final class Mover {

        /**
         * Changes a list.
         *
         * @param list the list
         */
        void move(List<String> list) {
            list.clear();
            list.add("a");
            if (list.size() == 1) {
                list.add("b");
            }
        }
    }
}
