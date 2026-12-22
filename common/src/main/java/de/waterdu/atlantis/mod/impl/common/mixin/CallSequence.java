package de.waterdu.atlantis.mod.impl.common.mixin;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Checks if a method of another mod still makes the calls that a mixin changes. A mixin that changes only some of them
 * can do more harm than none, for example lose an item, so its config plugin checks all of them first.
 */
@ApiStatus.Internal
public final class CallSequence {

    private CallSequence() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks that a method makes exactly the expected calls, in the order of its code. Only calls to methods with a
     * watched name count, so that a new call of the same kind is found too.
     *
     * @param type the class that has the method
     * @param method the name and the descriptor of the method, for example {@code run()V}
     * @param watched the names of the methods whose calls count
     * @param expected the calls as mixin targets, for example {@code Ljava/lang/Runnable;run()V}
     * @return {@code true} if the class has the method and the calls are the expected ones
     */
    public static boolean matches(ClassNode type, String method, Set<String> watched, List<String> expected) {
        for (var candidate : type.methods) {
            if (!method.equals(candidate.name + candidate.desc)) {
                continue;
            }

            var calls = new ArrayList<String>();
            for (var instruction : candidate.instructions) {
                if (instruction instanceof MethodInsnNode call && watched.contains(call.name)) {
                    calls.add("L" + call.owner + ";" + call.name + call.desc);
                }
            }

            return calls.equals(expected);
        }

        return false;
    }
}
