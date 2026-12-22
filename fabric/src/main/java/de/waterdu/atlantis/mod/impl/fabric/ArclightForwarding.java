package de.waterdu.atlantis.mod.impl.fabric;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import me.lucko.fabric.api.permissions.v0.PermissionCheckEvent;
import net.fabricmc.fabric.api.event.Event;

import java.util.Arrays;
import java.util.List;

/**
 * Tells if Arclight answers the checks of fabric-permissions-api with Bukkit. Arclight listens to
 * {@code PermissionCheckEvent} only with {@code compatibility.forward-permission = true}, which it reads once when the
 * server starts. The event does not show its listeners, so this class reads the setting from Arclight's config. Tested
 * with Arclight 1.21.1-1.0.1.
 */
final class ArclightForwarding {

    private static final String ARCLIGHT = "io.izzel.arclight.";
    private static final String CONFIG = ARCLIGHT + "i18n.ArclightConfig";

    /**
     * {@code true} if Arclight runs and passes the permission checks to Bukkit.
     */
    static final boolean ACTIVE = ArclightForwarding.read();

    private ArclightForwarding() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Reads the setting.
     *
     * @return the setting, {@code false} if Arclight does not run, or {@code true}, Arclight's default, if its config
     *     cannot be read
     */
    private static boolean read() {
        try {
            var spec = Class.forName(CONFIG).getMethod("spec").invoke(null);
            var compat = spec.getClass().getMethod("getCompat").invoke(spec);
            return (boolean) compat.getClass().getMethod("isForwardPermission").invoke(compat);
        } catch (ClassNotFoundException e) {
            return false;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            AtlantisLogger.warn("Cannot read forward-permission from the config of Arclight. Atlantis uses its default, true: {}", e.toString());
            return true;
        }
    }

    /**
     * Logs one warning at the server start if a mod answers permission checks while Arclight passes them to Bukkit,
     * because a deny of that mod does not count for an operator who has the level of the node. It counts for a node with
     * the default {@code ALL}.
     */
    static void warnAboutPermissionMods() {
        if (!ACTIVE) {
            return;
        }

        var listeners = ArclightForwarding.modListeners(PermissionCheckEvent.EVENT);
        if (!listeners.isEmpty()) {
            AtlantisLogger.warn("Arclight passes permission checks to Bukkit, and these mod classes answer them too: {}. Here, a deny of a permission mod counts for an operator only for a node that everyone has by default. Use a Bukkit permission plugin, or set forward-permission to false in arclight.conf.", String.join(", ", listeners));
        }
    }

    /**
     * Finds the listeners of an event that are not from Arclight. Fabric API has no method for it, so this reads the
     * private field {@code handlers} of its {@code ArrayBackedEvent}. Tested with Fabric API 0.116.17.
     *
     * @param event the event
     * @return the names of the classes of the listeners, without the suffix of a lambda. Empty if they cannot be read.
     */
    static List<String> modListeners(Event<?> event) {
        try {
            var field = event.getClass().getDeclaredField("handlers");
            field.setAccessible(true);
            return Arrays.stream((Object[]) field.get(event))
                    .map(listener -> listener.getClass().getName().replaceFirst("\\$\\$Lambda.*", ""))
                    .filter(name -> !name.startsWith(ARCLIGHT))
                    .distinct()
                    .toList();
        } catch (ReflectiveOperationException | RuntimeException e) {
            AtlantisLogger.debug("Cannot read the listeners of a Fabric API event: {}", e.toString());
            return List.of();
        }
    }
}
