package de.waterdu.atlantis.agent;

import com.sun.tools.attach.VirtualMachine;

/**
 * Loads Atlantis' agent into another JVM through a dynamic attach. Trident runs it as an external process
 * ({@code java -cp atlantis.jar de.waterdu.atlantis.agent.Attacher <pid> <agentJar>}), because a JVM can only attach
 * to itself with {@code -Djdk.attach.allowAttachSelf=true}. It must not touch Minecraft or Atlantis classes.
 */
public final class Attacher {

    /**
     * Prevents instances. This class must not use Atlantis' {@code ExceptionUtils}.
     */
    private Attacher() {
        throw new UnsupportedOperationException("Cannot instantiate this class");
    }

    /**
     * Attaches to the JVM with the process ID and loads the agent jar into it. The process exits with status 0 on
     * success, 1 on failure and 2 on wrong arguments.
     *
     * @param args the process ID of the target JVM, then the path of the agent jar
     */
    public static void main(String[] args) {
        if (args.length != 2) {
            System.err.println("Usage: java -cp <jar> de.waterdu.atlantis.agent.Attacher <pid> <agentJar>");
            System.exit(2);
            return;
        }

        try {
            var vm = VirtualMachine.attach(args[0]);
            try {
                vm.loadAgent(args[1]);
            } finally {
                vm.detach();
            }
        } catch (Exception e) {
            System.err.println("Could not attach to " + args[0] + ": " + e);
            System.exit(1);
        }
    }
}
