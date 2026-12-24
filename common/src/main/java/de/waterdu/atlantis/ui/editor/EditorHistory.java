package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.file.datatypes.PlayerData;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.world.InteractionResult;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps the last editor page of each player, so that an admin can leave the editor and return to the same page. A
 * click outside the screen of an {@link EditorPage} keeps the page and closes it. The command that opens the editor
 * then calls {@link #reopen}, which opens the kept page if the player still passes its permission gates, else the
 * first page above it that the player may still see. If nothing opens, the command opens the first page of the
 * editor.
 *
 * <pre>{@code
 * if (EditorHistory.reopen(PlayerReference.get(player)) == null) {
 *     AtlantisUI.open(player, new StartEditor());
 * }
 * }</pre>
 *
 * <p>A kept page is dropped when the player logs out, when a config of the addon that owns the page is read again,
 * and at a teardown of that addon.
 */
public final class EditorHistory {

    private static final Map<UUID, EditorPage> LAST = new ConcurrentHashMap<>();
    private static final Set<AddonContext> HOOKED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();

    private EditorHistory() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Keeps a page as the last editor page of a player.
     *
     * @param player the player
     * @param page the page
     */
    public static void remember(PlayerReference player, EditorPage page) {
        LAST.put(player.uuid(), page);

        var owner = page.ownerAddonId();
        if (owner != null) {
            var context = AddonContext.of(owner);
            if (HOOKED.add(context)) {
                context.record(() -> EditorHistory.forgetOwnedBy(owner));
            }
        }
    }

    /**
     * Opens the kept page of a player again, if the player still passes its permission gates and those of the pages
     * above it. Otherwise, it opens the first page above the kept page that the player may still see, with the same
     * check as at each change (see {@link EditorPage#allowsChange}). The kept page is forgotten in each case. If no
     * page is kept, or the player may see no page above it, nothing opens: then open the first page of the editor.
     *
     * @param player the player
     * @return the page that opens, or {@code null} if nothing opens
     */
    public static @Nullable Page reopen(PlayerReference player) {
        var page = EditorPage.firstAllowed(LAST.remove(player.uuid()), player);
        if (page == null) {
            return null;
        }

        AtlantisUI.open(player, page);
        return page;
    }

    /**
     * Gets the kept page of a player.
     *
     * @param player the UUID of the player
     * @return the page, or {@code null} if none is kept
     */
    public static @Nullable EditorPage last(UUID player) {
        return LAST.get(player);
    }

    /**
     * Forgets the kept page of a player.
     *
     * @param player the UUID of the player
     */
    public static void forget(UUID player) {
        LAST.remove(player);
    }

    /**
     * Forgets the kept pages that an addon owns.
     *
     * @param addonId the ID of the addon
     * @return the number of pages that were forgotten
     */
    public static int forgetOwnedBy(String addonId) {
        var count = 0;
        var iterator = LAST.values().iterator();
        while (iterator.hasNext()) {
            if (addonId.equals(iterator.next().ownerAddonId())) {
                iterator.remove();
                count++;
            }
        }

        return count;
    }

    /**
     * Registers the listeners that forget kept pages at a logout and when a config is read again. Only the first call
     * has an effect.
     */
    @ApiStatus.Internal
    public static void register() {
        if (REGISTERED.getAndSet(true)) {
            return;
        }

        Mods.modLoader().event(UEvent.LOG_OUT).listen(payload -> {
            EditorHistory.forget(payload.player().getUUID());
            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.READ_CONFIG).listen(payload -> {
            var config = payload.config();
            if (!PlayerData.class.isAssignableFrom(config.classes().getConfigurationClass())) {
                EditorHistory.forgetOwnedBy(config.owner());
            }

            return InteractionResult.PASS;
        });
    }
}
