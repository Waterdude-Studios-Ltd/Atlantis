package de.waterdu.atlantis.client;

import de.waterdu.atlantis.mod.impl.fabric.FabricMixinTargets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that the two mixins that fire {@code LEAVE_SERVER} at a reconfiguration still find their injection points. They
 * are not required, so the game only logs a warning if they do not.
 */
class ConfigurationStartMixinTest {

    /**
     * Checks that {@code handleConfigurationStart} calls the configuration start hook.
     */
    @Test
    void theConfigurationStartHookIsInjected() {
        ConfigurationStartMixinTest.assertCalls(ClientPacketListener.class, "handleConfigurationStart", "atlantis$onConfigurationStart");
    }

    /**
     * Checks that {@code clearClientLevel} calls the hook that fires the event if the first one did not.
     */
    @Test
    void theClearClientLevelHookIsInjected() {
        ConfigurationStartMixinTest.assertCalls(Minecraft.class, "clearClientLevel", "atlantis$onClearClientLevel");
    }

    /**
     * Checks that a method of a class calls the handler of an injector, after Mixin applied its mixins.
     *
     * @param target the class
     * @param method the name of the method
     * @param handler the name of the handler in the mixin
     */
    private static void assertCalls(Class<?> target, String method, String handler) {
        var node = new ClassNode();
        new ClassReader(FabricMixinTargets.retransform(target.getName())).accept(node, 0);
        var calls = node.methods.stream()
                .filter(candidate -> candidate.name.equals(method))
                .flatMap(candidate -> Arrays.stream(candidate.instructions.toArray()))
                .filter(MethodInsnNode.class::isInstance)
                .map(MethodInsnNode.class::cast)
                .filter(call -> call.owner.equals(Type.getInternalName(target)))
                .map(call -> call.name)
                .toList();

        assertThat(calls).anyMatch(name -> name.endsWith(handler));
    }
}
