package de.waterdu.atlantis.trident;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisConfigFinder;
import de.waterdu.atlantis.lang.LangRegistry;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.network.internal.MessageRegistry;
import de.waterdu.atlantis.network.internal.SyncedValues;
import de.waterdu.atlantis.permission.PermissionRegistry;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.CommandRegistry;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;

/**
 * Removes the registrations of a Tine from the Atlantis registries that {@link TineContext} does not undo, and counts
 * the registrations that a Tine still holds. It also records the Tines that made registrations that cannot be undone
 * at runtime, so that they need a restart for a reload or unload.
 */
public final class TineRegistries {

    public static final String LISTENERS = "listeners";
    public static final String COMMANDS = "commands";
    public static final String CONFIGS = "configs";
    public static final String TYPE_ADAPTERS = "type adapters";
    public static final String BOOTSTRAP_ENTRIES = "bootstrap entries";
    public static final String PAGES = "pages";
    public static final String PERMISSIONS = "permission nodes";
    public static final String LANG = "lang";
    public static final String MESSAGES = "message handlers";
    public static final String SYNCED = "synced values";
    public static final String UNDO_ACTIONS = "undo actions";

    private static final Map<String, Set<String>> RESTART_REQUIRED = new ConcurrentHashMap<>();

    private TineRegistries() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Closes the open pages of the Tine. Call it on the server thread, before {@code @Tine.Unbarb}.
     *
     * @param tineId the ID of the Tine
     * @return the number of closed pages
     */
    public static int closeUIs(String tineId) {
        return TineRegistries.safely(tineId, PAGES, () -> AtlantisUI.closeOwnedBy(tineId));
    }

    /**
     * Removes the registrations of the Tine that the undo actions of its {@link TineContext} do not cover. Call it on
     * the server thread, after the context is torn down. In this order, it:
     * <ol>
     *     <li>closes the open pages of the Tine</li>
     *     <li>removes the listeners and the commands of the Tine that are left</li>
     *     <li>saves and removes the configs of the Tine</li>
     *     <li>removes the type adapters of the Tine and rebuilds the Gson instances</li>
     *     <li>removes the bootstrap entries of the Tine</li>
     *     <li>removes the permission nodes and providers of the Tine</li>
     *     <li>removes the texts of the Tine</li>
     *     <li>removes the message and request handlers of the Tine, and fails its requests that wait for a reply</li>
     *     <li>removes the synced values of the Tine with their listeners, and the listeners that it added to other
     *     synced values</li>
     * </ol>
     * A step that fails is logged, and the next step runs.
     *
     * @param tineId the ID of the Tine
     * @return the number of removed registrations, by registry
     */
    public static Map<String, Integer> teardownRegistries(String tineId) {
        var removed = new LinkedHashMap<String, Integer>();
        removed.put(PAGES, TineRegistries.closeUIs(tineId));
        removed.put(LISTENERS, TineRegistries.safely(tineId, LISTENERS, () -> ListenerEvent.unlistenAll(tineId)));
        removed.put(COMMANDS, TineRegistries.safely(tineId, COMMANDS, () -> CommandRegistry.unregisterAll(tineId)));
        removed.put(CONFIGS, TineRegistries.safely(tineId, CONFIGS, () -> AtlantisConfigFinder.unregisterTine(tineId)));
        removed.put(TYPE_ADAPTERS, TineRegistries.safely(tineId, TYPE_ADAPTERS, () -> AtlantisConfig.invalidateTine(tineId)));
        removed.put(BOOTSTRAP_ENTRIES, TineRegistries.safely(tineId, BOOTSTRAP_ENTRIES, () -> Bootstrapper.removeTine(tineId)));
        removed.put(PERMISSIONS, TineRegistries.safely(tineId, PERMISSIONS, () -> PermissionRegistry.remove(tineId)));
        removed.put(LANG, TineRegistries.safely(tineId, LANG, () -> LangRegistry.remove(tineId)));
        removed.put(MESSAGES, TineRegistries.safely(tineId, MESSAGES, () -> MessageRegistry.removeTine(tineId)));
        removed.put(SYNCED, TineRegistries.safely(tineId, SYNCED, () -> SyncedValues.removeTine(tineId)));

        return removed;
    }

    /**
     * Counts the registrations that the Tine holds in each registry. After a teardown, a count other than zero shows
     * a leak.
     *
     * @param tineId the ID of the Tine
     * @return the number of registrations, by registry
     */
    public static Map<String, Integer> ownedRegistrations(String tineId) {
        var owned = new LinkedHashMap<String, Integer>();
        owned.put(LISTENERS, TineRegistries.safely(tineId, LISTENERS, () -> ListenerEvent.countAllOwnedBy(tineId)));
        owned.put(COMMANDS, TineRegistries.safely(tineId, COMMANDS, () -> CommandRegistry.countOwnedBy(tineId)));
        owned.put(CONFIGS, TineRegistries.safely(tineId, CONFIGS, () -> AtlantisConfigFinder.countOwnedBy(tineId)));
        owned.put(TYPE_ADAPTERS, TineRegistries.safely(tineId, TYPE_ADAPTERS, () -> AtlantisConfig.countTypeAdaptersOwnedBy(tineId)));
        owned.put(BOOTSTRAP_ENTRIES, TineRegistries.safely(tineId, BOOTSTRAP_ENTRIES, () -> Bootstrapper.countOwnedBy(tineId)));
        owned.put(PAGES, TineRegistries.safely(tineId, PAGES, () -> AtlantisUI.countOwnedBy(tineId)));
        owned.put(PERMISSIONS, TineRegistries.safely(tineId, PERMISSIONS, () -> PermissionRegistry.countOwnedBy(tineId)));
        owned.put(LANG, TineRegistries.safely(tineId, LANG, () -> LangRegistry.countOwnedBy(tineId)));
        owned.put(MESSAGES, TineRegistries.safely(tineId, MESSAGES, () -> MessageRegistry.countOwnedBy(tineId)));
        owned.put(SYNCED, TineRegistries.safely(tineId, SYNCED, () -> SyncedValues.countOwnedBy(tineId)));
        var context = TineContext.find(tineId);
        owned.put(UNDO_ACTIONS, context == null ? 0 : context.size());

        return owned;
    }

    /**
     * Records that the Tine made a registration that cannot be undone at runtime, such as registry injection, a
     * dimension type or a chunk generator. The Tine then needs a restart for a reload or unload.
     *
     * @param tineId the ID of the Tine
     * @param reason what the Tine registered
     */
    public static void markRestartRequired(String tineId, String reason) {
        if (RESTART_REQUIRED.computeIfAbsent(tineId, __ -> ConcurrentHashMap.newKeySet()).add(reason)) {
            TridentLogger.debug("Tine {} {}, so it needs a restart to reload or unload", tineId, reason);
        }
    }

    /**
     * @param tineId the ID of the Tine
     * @return why the Tine needs a restart for a reload or unload, or {@code null} if it does not
     */
    public static @Nullable String restartRequiredReason(String tineId) {
        var reasons = RESTART_REQUIRED.get(tineId);
        if (reasons == null || reasons.isEmpty()) {
            return null;
        }
        return String.join(", ", new LinkedHashSet<>(reasons));
    }

    /**
     * Removes all restart marks. Use only in tests.
     */
    @VisibleForTesting
    public static void clearForTesting() {
        RESTART_REQUIRED.clear();
    }

    /**
     * Runs the step and logs what it throws.
     *
     * @param tineId the ID of the Tine
     * @param registry the name of the registry of the step
     * @param step the step, which returns a count
     * @return the count, or 0 if the step throws
     */
    private static int safely(String tineId, String registry, IntSupplier step) {
        try {
            return step.getAsInt();
        } catch (RuntimeException | LinkageError e) {
            TridentLogger.error("Cannot process the " + registry + " of Tine " + tineId, e);
            return 0;
        }
    }
}
