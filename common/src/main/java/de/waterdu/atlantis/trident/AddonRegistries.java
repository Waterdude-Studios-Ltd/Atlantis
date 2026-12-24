package de.waterdu.atlantis.trident;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisConfigFinder;
import de.waterdu.atlantis.lang.LangRegistry;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.network.internal.MessageRegistry;
import de.waterdu.atlantis.network.internal.SyncedValues;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.permission.PermissionRegistry;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.CommandRegistry;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;

/**
 * Removes the registrations of an addon from the Atlantis registries that {@link AddonContext} does not undo, and
 * counts the registrations that an addon still holds. It also records the addons that made registrations that cannot be
 * undone at runtime, so that they need a restart for a reload or unload.
 */
public final class AddonRegistries {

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

    /**
     * The restart reason of an addon whose {@link Addon.Client} method ran on this client. Its client part cannot run
     * again, so the addon cannot reinitialize, reload, hotswap or unload until the game restarts.
     */
    public static final String CLIENT_PART = "has a client part";

    /**
     * The restart reason of an addon whose {@code client} value is {@code required}.
     */
    public static final String REQUIRED_ON_CLIENTS = "is required on every client";

    /**
     * The restart reason of an addon whose failed change could not be undone.
     */
    public static final String UNDO_FAILED = "a failed change could not be undone";

    private static final Set<String> NO_CONTENT = Set.of(CLIENT_PART, REQUIRED_ON_CLIENTS, UNDO_FAILED);
    private static final Map<String, Set<String>> RESTART_REQUIRED = new ConcurrentHashMap<>();

    private AddonRegistries() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Closes the open pages of the addon. Call it on the server thread, before {@code @Addon.Teardown}.
     *
     * @param addonId the ID of the addon
     * @return the number of closed pages
     */
    public static int closeUIs(String addonId) {
        return AddonRegistries.safely(addonId, PAGES, () -> AtlantisUI.closeOwnedBy(addonId));
    }

    /**
     * Removes the registrations of the addon that the undo actions of its {@link AddonContext} do not cover. Call it on
     * the server thread, after the context is torn down. In this order, it:
     * <ol>
     *     <li>closes the open pages of the Addon</li>
     *     <li>removes the listeners and the commands of the addon that are left</li>
     *     <li>saves and removes the configs of the Addon</li>
     *     <li>removes the type adapters of the addon and rebuilds the Gson instances</li>
     *     <li>removes the bootstrap entries of the Addon</li>
     *     <li>removes the permission nodes and providers of the Addon</li>
     *     <li>removes the texts of the Addon</li>
     *     <li>removes the message and request handlers of the addon, and fails its requests that wait for a reply</li>
     *     <li>removes the synced values of the addon with their listeners, and the listeners that it added to other
     *     synced values</li>
     *     <li>turns the messages and synced values of the addon off for the clients, until its next setup</li>
     * </ol>
     * A step that fails is logged, and the next step runs.
     *
     * @param addonId the ID of the addon
     * @return the number of removed registrations, by registry
     */
    public static Map<String, Integer> teardownRegistries(String addonId) {
        return AddonRegistries.teardownRegistries(addonId, false);
    }

    /**
     * Removes the registrations of the addon as {@link #teardownRegistries(String)} does.
     *
     * @param addonId the ID of the addon
     * @param keepConfigs {@code true} to keep the configs, type adapters and bootstrap entries, because content of the
     *     addon that stays registered can read them
     * @return the number of removed registrations, by registry
     */
    @ApiStatus.Internal
    public static Map<String, Integer> teardownRegistries(String addonId, boolean keepConfigs) {
        var removed = new LinkedHashMap<String, Integer>();
        removed.put(PAGES, AddonRegistries.closeUIs(addonId));
        removed.put(LISTENERS, AddonRegistries.safely(addonId, LISTENERS, () -> ListenerEvent.unlistenAll(addonId)));
        removed.put(COMMANDS, AddonRegistries.safely(addonId, COMMANDS, () -> CommandRegistry.unregisterAll(addonId)));
        if (!keepConfigs) {
            removed.put(CONFIGS, AddonRegistries.safely(addonId, CONFIGS, () -> AtlantisConfigFinder.unregisterAddon(addonId)));
            removed.put(TYPE_ADAPTERS, AddonRegistries.safely(addonId, TYPE_ADAPTERS, () -> AtlantisConfig.invalidateAddon(addonId)));
            removed.put(BOOTSTRAP_ENTRIES, AddonRegistries.safely(addonId, BOOTSTRAP_ENTRIES, () -> Bootstrapper.removeAddon(addonId)));
        }

        removed.put(PERMISSIONS, AddonRegistries.safely(addonId, PERMISSIONS, () -> PermissionRegistry.remove(addonId)));
        removed.put(LANG, AddonRegistries.safely(addonId, LANG, () -> LangRegistry.remove(addonId)));
        removed.put(MESSAGES, AddonRegistries.safely(addonId, MESSAGES, () -> MessageRegistry.removeAddon(addonId)));
        removed.put(SYNCED, AddonRegistries.safely(addonId, SYNCED, () -> SyncedValues.removeAddon(addonId)));
        Handshake.turnOff(addonId);

        return removed;
    }

    /**
     * Counts the registrations that the addon holds in each registry. After a teardown, a count other than zero shows
     * a leak.
     *
     * @param addonId the ID of the addon
     * @return the number of registrations, by registry
     */
    public static Map<String, Integer> ownedRegistrations(String addonId) {
        var owned = new LinkedHashMap<String, Integer>();
        owned.put(LISTENERS, AddonRegistries.safely(addonId, LISTENERS, () -> ListenerEvent.countAllOwnedBy(addonId)));
        owned.put(COMMANDS, AddonRegistries.safely(addonId, COMMANDS, () -> CommandRegistry.countOwnedBy(addonId)));
        owned.put(CONFIGS, AddonRegistries.safely(addonId, CONFIGS, () -> AtlantisConfigFinder.countOwnedBy(addonId)));
        owned.put(TYPE_ADAPTERS, AddonRegistries.safely(addonId, TYPE_ADAPTERS, () -> AtlantisConfig.countTypeAdaptersOwnedBy(addonId)));
        owned.put(BOOTSTRAP_ENTRIES, AddonRegistries.safely(addonId, BOOTSTRAP_ENTRIES, () -> Bootstrapper.countOwnedBy(addonId)));
        owned.put(PAGES, AddonRegistries.safely(addonId, PAGES, () -> AtlantisUI.countOwnedBy(addonId)));
        owned.put(PERMISSIONS, AddonRegistries.safely(addonId, PERMISSIONS, () -> PermissionRegistry.countOwnedBy(addonId)));
        owned.put(LANG, AddonRegistries.safely(addonId, LANG, () -> LangRegistry.countOwnedBy(addonId)));
        owned.put(MESSAGES, AddonRegistries.safely(addonId, MESSAGES, () -> MessageRegistry.countOwnedBy(addonId)));
        owned.put(SYNCED, AddonRegistries.safely(addonId, SYNCED, () -> SyncedValues.countOwnedBy(addonId)));
        var context = AddonContext.find(addonId);
        owned.put(UNDO_ACTIONS, context == null ? 0 : context.size());

        return owned;
    }

    /**
     * Records that the addon made a registration that cannot be undone at runtime, such as registry injection, a
     * dimension type or a chunk generator. The addon then needs a restart for a reload or unload.
     *
     * @param addonId the ID of the addon
     * @param reason what the addon registered
     */
    public static void markRestartRequired(String addonId, String reason) {
        if (RESTART_REQUIRED.computeIfAbsent(addonId, __ -> ConcurrentHashMap.newKeySet()).add(reason)) {
            TridentLogger.debug("Addon {} {}, so it needs a restart to reload or unload", addonId, reason);
        }
    }

    /**
     * @param addonId the ID of the addon
     * @return why the addon needs a restart for a reload or unload, or {@code null} if it does not
     */
    public static @Nullable String restartRequiredReason(String addonId) {
        var reasons = RESTART_REQUIRED.get(addonId);
        if (reasons == null || reasons.isEmpty()) {
            return null;
        }
        return String.join(", ", new LinkedHashSet<>(reasons));
    }

    /**
     * Checks if the addon needs a restart for one reason.
     *
     * @param addonId the ID of the addon
     * @param reason the reason, such as {@link #CLIENT_PART}
     * @return {@code true} if {@link #markRestartRequired(String, String)} recorded the reason for the addon
     */
    public static boolean isRestartRequired(String addonId, String reason) {
        var reasons = RESTART_REQUIRED.get(addonId);
        return reasons != null && reasons.contains(reason);
    }

    /**
     * Checks if the addon registered content that a world can hold: it has a restart reason other than its client part
     * and a failed undo, such as a listener of registry injection, a chunk generator, a dimension type, or a runtime level
     * that stays and uses the classes of the addon.
     *
     * @param addonId the ID of the addon
     * @return {@code true} if the addon registered such content
     */
    @ApiStatus.Internal
    public static boolean hasContent(String addonId) {
        return RESTART_REQUIRED.getOrDefault(addonId, Set.of()).stream().anyMatch(reason -> !NO_CONTENT.contains(reason));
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
     * @param addonId the ID of the addon
     * @param registry the name of the registry of the step
     * @param step the step, which returns a count
     * @return the count, or 0 if the step throws
     */
    private static int safely(String addonId, String registry, IntSupplier step) {
        try {
            return step.getAsInt();
        } catch (RuntimeException | LinkageError e) {
            TridentLogger.error("Cannot process the " + registry + " of addon " + addonId, e);
            return 0;
        }
    }
}
