package de.waterdu.atlantis.file;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.playerdata.AtlantisPlayer;
import de.waterdu.atlantis.self.AtlantisCommand;
import de.waterdu.atlantis.ui.api.button.Decorations;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.internal.FontUtils;
import de.waterdu.atlantis.util.config.Leaderboard;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Registers the configs of Atlantis and gives access to its player data and page decorations.
 */
public final class AtlantisData {

    private static final long READ_WARNING_MILLIS = 30_000L;
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);
    private static volatile Map<Class<? extends Page>, Decorations> mappedDecorations = Map.of();

    private AtlantisData() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Registers the configs of Atlantis and loads the fonts. Runs only once. When the configs are ready, maps the
     * decorations. When the settings are read, sets the thread pool size and schedules the async autosave and the leaderboard
     * recalculation. The decorations are mapped again after each read of the {@link Decorations} config.
     */
    public static void register() {
        if (!AtlantisData.REGISTERED.get()) {
            AtlantisData.listenForDecorationReads();
            AtlantisConfigFinder.init(false);

            Atlantis.CONFIG.enqueue(AtlantisData::mapDecorations);
            AtlantisData.applySettingsWhenRead(READ_WARNING_MILLIS);

            try {
                FontUtils.init();
            } catch (Exception e) {
                AtlantisLogger.error("Failed to init FontHelper: {}", e.getMessage());
            }

            AtlantisData.REGISTERED.set(true);
        }
    }

    /**
     * Applies the settings after their newest read ended. Before that, {@link Settings#get()} gives the defaults, also when the
     * configs are ready. Nothing waits for it. If the read fails, the defaults apply. If it does not end in time, one warning
     * says so, and the settings still apply when it ends.
     *
     * @param warningMillis the milliseconds until the warning
     */
    @VisibleForTesting
    static void applySettingsWhenRead(long warningMillis) {
        var config = AtlantisConfig.find(Atlantis.ID, Settings.class);
        var read = config == null ? CompletableFuture.completedFuture(false) : config.lastRead();
        read.handle((result, error) -> Settings.get()).thenAccept(AtlantisData::apply).exceptionally(error -> {
            AtlantisLogger.error("Failed to apply the settings of Atlantis", error);
            return null;
        });
        read.copy().orTimeout(warningMillis, TimeUnit.MILLISECONDS).whenComplete((result, error) -> {
            if (error instanceof TimeoutException) {
                AtlantisLogger.warn("The read of atlantis.aon did not end in {} seconds, so its thread count, autosave and leaderboard settings have not applied yet", TimeUnit.MILLISECONDS.toSeconds(warningMillis));
            }
        });
    }

    /**
     * Sets the size of the thread pool, and schedules the async autosave and the leaderboard recalculation.
     *
     * @param settings the settings
     */
    private static void apply(Settings settings) {
        var threads = settings.getThreads();
        if (threads <= 0) {
            threads = AtlantisData.automaticThreadCount(AtlantisCommand.countAtlantisMods());
            AtlantisLogger.info("Automatically creating {} threads", threads);
        } else {
            AtlantisLogger.info("Creating {} threads", threads);
        }

        Atlantis.THREAD_POOL.setSize(threads);

        if (settings.isUseAsyncAutosaver()) {
            var delay = settings.getAsyncSaveDelaySeconds();
            Atlantis.THREAD_POOL.scheduleAtFixedRate(AtlantisConfig::asyncSave, delay, delay, TimeUnit.SECONDS);
        }

        if (settings.getLeaderboardRecalculateGapSeconds() > 0) {
            var delay = settings.getLeaderboardRecalculateGapSeconds();
            var multithreaded = settings.isLeaderboardMultithreadedRecalculate();
            Atlantis.THREAD_POOL.scheduleAtFixedRate(() -> Leaderboard.recalculateAll(multithreaded), delay, delay, TimeUnit.SECONDS);
        }
    }

    /**
     * Maps the decorations again after each read of the {@link Decorations} config.
     */
    @VisibleForTesting
    static void listenForDecorationReads() {
        Mods.modLoader().event(UEvent.READ_CONFIG).listen(payload -> {
            if (Decorations.class.equals(payload.config().classes().getConfigurationClass())) {
                AtlantisData.mapDecorations();
            }
            return InteractionResult.PASS;
        });
    }

    /**
     * Gets the thread count to use when the settings do not set one.
     *
     * @param atlantisMods the number of mods that use Atlantis
     * @return two threads for each mod plus one, and at least {@link Atlantis#DEFAULT_THREADS}
     */
    public static int automaticThreadCount(int atlantisMods) {
        return Math.max(Atlantis.DEFAULT_THREADS, atlantisMods * 2 + 1);
    }

    /**
     * Maps each {@link Decorations} config to the page class that it is for. The new mapping replaces the old one in
     * one step, so a page that opens during the mapping sees the old or the new mapping, never an empty one.
     */
    public static void mapDecorations() {
        var mapping = new HashMap<Class<? extends Page>, Decorations>();
        for (var def : Atlantis.CONFIG.all(Decorations.class)) {
            if (def.pageClass() != null) {
                mapping.put(def.pageClass(), def);
            }
        }

        AtlantisData.mappedDecorations = Map.copyOf(mapping);
    }

    /**
     * @return {@code null} if no decorations are set for the class of the page
     */
    public static Decorations decorations(Page page) {
        return AtlantisData.decorations(page.getClass());
    }

    /**
     * Gets the decorations of a page class. If the mapping has none, for example for an addon that was loaded after the
     * last mapping, the loaded decorations are searched, and a match is mapped.
     *
     * @param page the page class
     * @return {@code null} if no decorations are set for the class
     */
    public static Decorations decorations(Class<? extends Page> page) {
        var mapped = AtlantisData.mappedDecorations.get(page);
        if (mapped != null) {
            return mapped;
        }

        for (var def : Atlantis.CONFIG.all(Decorations.class)) {
            if (def.pageClass() == page) {
                AtlantisData.mapDecorations();
                return def;
            }
        }

        return null;
    }

    /**
     * Gets the data with {@link #get(Player)} if the player is online, or else with {@link #get(UUID)}.
     *
     * @param player the player
     * @return a future of the data
     */
    public static CompletableFuture<AtlantisPlayer> get(PlayerReference player) {
        var entity = player.entity();
        return entity == null ? AtlantisData.get(player.uuid()) : AtlantisData.get(entity);
    }

    /**
     * Same as {@link #get(UUID)}. Also updates the stored name of the player.
     */
    public static CompletableFuture<AtlantisPlayer> get(Player player) {
        return AtlantisData.get(player.getUUID()).whenComplete((p, err) -> {
            if (p != null) {
                p.setNameAndUpdate(player.getName().getString());
            }
        });
    }

    /**
     * Creates and saves the data if it does not exist.
     */
    public static CompletableFuture<AtlantisPlayer> get(UUID uuid) {
        return Atlantis.CONFIG.getForOrPut(AtlantisPlayer.class, uuid, () -> new AtlantisPlayer(uuid));
    }

    /**
     * Unlike {@link #get(UUID)}, this does not create the data.
     *
     * @return a future of {@code null} if the name is not known
     */
    public static CompletableFuture<AtlantisPlayer> get(String name) {
        return Atlantis.CONFIG.get(AtlantisPlayer.class, name);
    }

    /**
     * Does not wait for storage, and does not create data. If the data is not in memory, it starts to load it, so
     * that a later call can give the head with the skin.
     *
     * @return a plain player head if the data is not available yet
     */
    public static ItemStack headItem(UUID uuid) {
        var pd = Atlantis.CONFIG.get(AtlantisPlayer.class, uuid).getNow(null);
        return pd == null ? new ItemStack(Items.PLAYER_HEAD) : pd.headItem();
    }
}
