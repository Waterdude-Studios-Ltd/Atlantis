package de.waterdu.atlantis;

import com.google.common.collect.Lists;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.file.auto.LoadOrder;
import de.waterdu.atlantis.file.comment.AonComment;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.storage.Database;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.WorldGuard;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Holds the global Atlantis settings, loaded from {@code atlantis.aon} before every other config.
 */
@FileBackedObject(mod = Atlantis.ID, path = "atlantis.aon", order = LoadOrder.FIRST)
@AonComment(value = {"Atlantis global settings", "These settings affect everything using Atlantis.", "Be sure to periodically update this file, ensuring you have good settings for performance!"}, indents = {3,2,2})
public class Settings implements Configuration {

    private static final Settings DEFAULTS = new Settings();
    private static final String SYSTEM_PROPERTY_PREFIX = "atlantis.";

    @AonComment({"The number of threads Atlantis should use.", "-1 will automatically assign a value based on the number of plugins in use.", "Default: -1"})
    private int threads = -1;

    @AonComment({"Whether to save files automatically, asynchronously.", "Default: true"})
    private boolean useAsyncAutosaver = true;

    @AonComment({"When player data should be invalidated on player join/leave.", "Options: NEVER, DATABASE, ALWAYS.", "Default: DATABASE"})
    private EvictionMode playerDataEvictionAlgorithm = EvictionMode.DATABASE;

    @AonComment({"How many seconds between each async autosave, if enabled.", "Default: 60"})
    private long asyncSaveDelaySeconds = 60;

    @AonComment({"How many milliseconds to put between each individual file save.", "Default: 30"})
    private long dataSaveDelay = 30;

    @AonComment({"How many seconds the server waits for data to save when it stops.", "Default: 30"})
    private long shutdownSaveTimeout = 30;

    @AonComment({"How many milliseconds between each attempt at executing config scheduled tasks.", "Default: 500"})
    private long scheduledTaskDelay = 500;

    @AonComment({"How many milliseconds a second click must be within on a page to be considered a double click.", "Default: 250"})
    private long doubleClickDelay = 250;

    @AonComment({"Logging level at which load messages are logged to.", "Options: ERROR, WARN, INFO, DEBUG, NONE", "Default: DEBUG"})
    private AtlantisLogger.Severity logLoadMessages = AtlantisLogger.Severity.DEBUG;

    @AonComment({"Logging level at which intercepted packets are logged to.", "Options: ERROR, WARN, INFO, DEBUG, NONE", "Default: NONE"})
    private AtlantisLogger.Severity logPackets = AtlantisLogger.Severity.NONE;

    @AonComment({"Whether a present and registered placeholder API should be used in the processing of text in pages.", "Default: true"})
    private boolean usePlaceholdersInPages = true;

    @AonComment({"How many seconds until a cached player skin is invalidated and is looked up from Mojang again.", "Default: 120960"})
    private long skinLookupRetrySeconds = 120960;

    @AonComment({"How many seconds to wait before a player skin that could not be found is looked up again.", "Default: 300"})
    private long missingSkinRetrySeconds = 300;

    @AonComment({"How many seconds until a leaderboard times out when trying to load data.", "Default: 5"})
    private long leaderboardGetDataTimeoutSeconds = 5;

    @AonComment({"How many seconds between automatic leaderboard recalculations.", "Default: 120"})
    private long leaderboardRecalculateGapSeconds = 120;

    @AonComment({"Whether leaderboards recalculate using multiple threads.", "Default: true"})
    private boolean leaderboardMultithreadedRecalculate = true;

    @AonComment({"Default event priority to register occasion event handlers with if not specified.", "Options: HIGHEST, HIGH, NORMAL, LOW, LOWEST.", "Default: HIGHEST"})
    private UEvent.Priority occasionsDefaultEventHandlerPriority = UEvent.Priority.HIGHEST;

    @AonComment({"Whether Atlantis should send a public broadcast when Water joins.", "Default: true"})
    private boolean atlantisPublicMessage = true;

    @AonComment({"Whether Atlantis checks Fabric mods, addons and mods in 'updateUrls' for updates.", "NeoForge mods that declare an update URL follow 'versionCheck' in 'fml.toml' instead.", "Default: true"})
    private boolean versionCheck = true;

    @AonComment({"URLs of update files in NeoForge's format by mod ID, used to check mods for updates.", "These replace the URL that a mod declares. Use them to check a Fabric mod against its NeoForge update file."})
    private Map<String, String> updateUrls = new HashMap<>();

    @AonComment({"Whether Trident may hotswap, reload, load and unload addons at runtime.", "Reinitializing a reloadable addon is always allowed.", "The system property 'atlantis.trident.hotswap.enabled' overrides this.", "Default: false"})
    private boolean tridentHotswapEnabled = false;

    @AonComment({"Whether Trident attaches the Atlantis agent with a helper process when it was not given with '-javaagent'.", "The system property 'atlantis.trident.hotswap.attach' overrides this.", "Default: false"})
    private boolean tridentHotswapAttach = false;

    @AonComment({"Whether Trident watches the addon folders (config/atlantis/trident and mods) and the dev addon for changes.", "Options: AUTO, ON, OFF. AUTO watches only when a dev addon is set with 'atlantis.trident.dev'.", "The system property 'atlantis.trident.watch' overrides this.", "Default: AUTO"})
    private TridentWatch tridentWatch = TridentWatch.AUTO;

    @AonComment({"What Trident does when the watcher sees a changed addon.", "Options: HOTSWAP, RELOAD, NOTIFY.", "The system property 'atlantis.trident.watch.action' overrides this.", "Default: HOTSWAP"})
    private TridentWatchAction tridentWatchAction = TridentWatchAction.HOTSWAP;

    @AonComment({"Whether a reinitialize or reload replays the login event of each online player to the addon.", "An addon can turn this off with 'reloadReplaysLogins' in its addon.json.", "The system property 'atlantis.trident.reload.replayLogins' overrides this.", "Default: true"})
    private boolean tridentReloadReplayLogins = true;

    @AonComment({"Whether Atlantis refuses to open a world when an installed addon failed or was skipped when the game started, or failed in a REGISTRY_INJECT listener while the world loaded.", "Without the addon, the game drops its levels, blocks and items from the world.", "The system property 'atlantis.trident.requireAllAddons' overrides this.", "Default: false"})
    private boolean tridentRequireAllAddons = false;

    @AonComment({"Whether to remove extra data after a schematic is prepared for placement.", "Default: true"})
    private boolean cleanSchematicsAfterPrepare = true;

    @AonComment({"Whether schematics placed with '/atlantis schematic' should ignore air blocks.", "Default: true"})
    private boolean schematicIgnoreAir = true;

    @AonComment({"Whether schematics placed with '/atlantis schematic' should use an async placement strategy.", "Default: false"})
    private boolean schematicAsync = false;

    @AonComment({"Number of blocks to place per schematic placement step when using '/atlantis schematic'.", "Default: 500"})
    private int schematicBlocksPerStep = 500;

    @AonComment({"Number of ticks per schematic placement step when using '/atlantis schematic'.", "Default: 1"})
    private int schematicTicksPerStep = 1;

    @AonComment({"Number of schematic placements to hold in history for '/atlantis undo'.", "Default: 10"})
    private int schematicHistoryDepth = 10;

    @AonComment({"Whether the mod ID of a data type is prefixed to database table names.", "Default: true"})
    private boolean modIdPrefixOnTableNames = true;

    @AonComment({"Database schema to use instead of each mod's mod ID.", "Default: N/A"})
    private String globalDatabaseSchemaOverride = "";

    @AonComment({"Whether warnings are sent to console if player login/logout callbacks are missing.", "Default: true"})
    private boolean warnForMissingCallbacks = true;

    @AonComment({"Whether Atlantis will create an example Atlantis level at a start without any level in levels.json.", "Default: false"})
    private boolean createDefaultAtlantisLevel = false;

    @AonComment({"Whether mods, addons and admins can create levels while the server runs.", "Default: true"})
    private boolean runtimeLevelsEnabled = true;

    @AonComment({"The maximum number of runtime levels that can exist at the same time.", "Default: 32"})
    private int runtimeLevelsMax = 32;

    @AonComment({"How many days Atlantis remembers a removed runtime level, so that players who logged out in it go to the spawn when they log in.", "Default: 90"})
    private int runtimeLevelsRemovedKeyRetentionDays = 90;

    @AonComment({"How many ticks a removed runtime level can take to unload its chunks before Atlantis unloads its entities itself.", "Default: 200"})
    private int runtimeLevelsDrainTimeoutTicks = 200;

    @AonComment({"The maximum number of entries in an archive that a runtime level is copied from.", "Default: 200000"})
    private int runtimeLevelsArchiveMaxEntries = 200000;

    @AonComment({"The maximum number of bytes that an archive for a runtime level can extract to.", "Default: 8589934592"})
    private long runtimeLevelsArchiveMaxBytes = 8L * 1024 * 1024 * 1024;

    @AonComment({"The default maximum number of chunks that an in-memory runtime level keeps in memory.", "Default: 4096"})
    private int runtimeLevelsMemoryDefaultChunkCap = 4096;

    @AonComment({"Whether runtime levels can add dimension types while the server runs. A player who enters a level with such a type is reconfigured, which works like a relog.", "Default: false"})
    private boolean runtimeDimensionTypesEnabled = false;

    @AonComment({"How many seconds must pass before a player can be reconfigured again for a runtime dimension type.", "Default: 10"})
    private int runtimeDimensionTypesCooldownSeconds = 10;

    @AonComment({"How many seconds Atlantis waits for a reconfigured player to finish configuration before it forgets the target level. If such a player logs in again while the game still handles the end of the old connection, the login waits for at most this time too.", "Default: 30"})
    private int runtimeDimensionTypesConfigurationTimeoutSeconds = 30;

    @AonComment({"How many milliseconds of each second the server can use to decode the messages that one player sends to addons, after the burst.", "Atlantis drops the messages above it, and logs a line for each player and minute.", "Minimum: 5. Maximum: 500. Default: 30"})
    private int networkDecodeMillisPerSecond = 30;

    @AonComment({"How many milliseconds the server can use at once to decode the messages that one player sends to addons.", "Minimum: 100. Maximum: 10000. Default: 300"})
    private int networkDecodeBurstMillis = 300;

    @AonComment({"How many milliseconds the server can use to decode one message that a player sends to an addon.", "Raise it if an addon sends messages with very many item stacks. The longer it is, the longer one message can hold up a tick.", "Minimum: 20. Maximum: network_decode_burst_millis. Default: 50"})
    private int networkDecodeMessageMillis = 50;

    @AonComment({"How many milliseconds of each second the server can use to read the item stacks in the inventory clicks of one player.", "A crafted click could otherwise stop the network of the server. This is time on a network thread, not on the server thread.", "One click can take 5 times this, and all clicks at once 20 times. A player above the second limit gets their inventory sent again and can click again.", "A click above the first limit disconnects the player, as one that Minecraft cannot read. Atlantis logs a line for each player and minute.", "The limit covers the packets of Minecraft, not the messages of other mods. On a server in offline mode, a client gets the time again with each new name.", "0 turns the limit off. Minimum: 20. Maximum: 1000. Default: 100"})
    private int networkItemPacketMillisPerSecond = 100;

    @AonComment({"How many milliseconds to wait for Redis acknowledgements before proceeding with syncing.", "Default: 2000"})
    private long redisAckMilliseconds = 2000;

    @AonComment({"Whether to use SSL when establishing a Redis connection.", "Default: true"})
    private boolean redisSSL = true;

    @AonComment({"The number of connections to use in database connection pools by default.", "Default: 10"})
    private int defaultDatabaseConnections = 10;

    @AonComment({"Key/value pairs of HikariCP database properties."})
    private Map<String, String> hikariProperties = new HashMap<>();

    @AonComment({"Remapped database names to alter the default mod ID based database names."})
    private Map<String, String> remappedDatabaseNames = new HashMap<>();

    @AonComment({"Pinned decoration items in the page decorator.", "Can be modified in-game from within the decorator."})
    private List<ConfigurableItemStack> pinnedDecorations = Lists.newArrayList(
            ConfigurableItemStack.of("white_stained_glass_pane"),
            ConfigurableItemStack.of("orange_stained_glass_pane"),
            ConfigurableItemStack.of("magenta_stained_glass_pane"),
            ConfigurableItemStack.of("light_blue_stained_glass_pane"),
            ConfigurableItemStack.of("yellow_stained_glass_pane"),
            ConfigurableItemStack.of("lime_stained_glass_pane"),
            ConfigurableItemStack.of("pink_stained_glass_pane"),
            ConfigurableItemStack.of("gray_stained_glass_pane"),
            ConfigurableItemStack.of("light_gray_stained_glass_pane"),
            ConfigurableItemStack.of("cyan_stained_glass_pane"),
            ConfigurableItemStack.of("purple_stained_glass_pane"),
            ConfigurableItemStack.of("blue_stained_glass_pane"),
            ConfigurableItemStack.of("brown_stained_glass_pane"),
            ConfigurableItemStack.of("green_stained_glass_pane"),
            ConfigurableItemStack.of("red_stained_glass_pane"),
            ConfigurableItemStack.of("black_stained_glass_pane")
    );

    @AonComment({"Remappings for parsed item stacks."})
    private Map<String, String> remappedParsedItemStacks = new HashMap<>();

    private transient List<Item> parsedPinnedDecorations = null;
    
    /**
     * Creates the default settings. Fills the default HikariCP properties, an example database remap and the
     * remaps for Poké Ball item names.
     */
    public Settings() {
        this.hikariProperties.put("cachePrepStmts", "true");
        this.hikariProperties.put("prepStmtCacheSize", "250");
        this.hikariProperties.put("prepStmtCacheSqlLimit", "2048");
        this.hikariProperties.put("useServerPrepStmts", "true");
        this.hikariProperties.put("cacheCallableStmts", "true");
        this.hikariProperties.put("alwaysSendSetIsolation", "false");
        this.hikariProperties.put("cacheServerConfiguration", "true");
        this.hikariProperties.put("elideSetAutoCommits", "true");
        this.hikariProperties.put("useLocalSessionState", "true");
        this.hikariProperties.put("characterEncoding","UTF-8");
        this.hikariProperties.put("passwordCharacterEncoding", "UTF-8");
        this.hikariProperties.put("useUnicode","true");
        this.hikariProperties.put("maxLifetime", "1800000");
        this.hikariProperties.put("driverClassName", "com.mysql.cj.jdbc.Driver");

        this.remappedDatabaseNames.put("exampleold", "exampleremap");

        this.remappedParsedItemStacks.put("pixelmon:beast_ball", "#pokeball beast_ball #end");
        this.remappedParsedItemStacks.put("beast_ball", "#pokeball beast_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:cherish_ball", "#pokeball cherish_ball #end");
        this.remappedParsedItemStacks.put("cherish_ball", "#pokeball cherish_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:dive_ball", "#pokeball dive_ball #end");
        this.remappedParsedItemStacks.put("dive_ball", "#pokeball dive_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:dream_ball", "#pokeball dream_ball #end");
        this.remappedParsedItemStacks.put("dream_ball", "#pokeball dream_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:dusk_ball", "#pokeball dusk_ball #end");
        this.remappedParsedItemStacks.put("dusk_ball", "#pokeball dusk_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:fast_ball", "#pokeball fast_ball #end");
        this.remappedParsedItemStacks.put("fast_ball", "#pokeball fast_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:friend_ball", "#pokeball friend_ball #end");
        this.remappedParsedItemStacks.put("friend_ball", "#pokeball friend_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:great_ball", "#pokeball great_ball #end");
        this.remappedParsedItemStacks.put("great_ball", "#pokeball great_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:gs_ball", "#pokeball gs_ball #end");
        this.remappedParsedItemStacks.put("gs_ball", "#pokeball gs_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:heal_ball", "#pokeball heal_ball #end");
        this.remappedParsedItemStacks.put("heal_ball", "#pokeball heal_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:heavy_ball", "#pokeball heavy_ball #end");
        this.remappedParsedItemStacks.put("heavy_ball", "#pokeball heavy_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:level_ball", "#pokeball level_ball #end");
        this.remappedParsedItemStacks.put("level_ball", "#pokeball level_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:love_ball", "#pokeball love_ball #end");
        this.remappedParsedItemStacks.put("love_ball", "#pokeball love_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:lure_ball", "#pokeball lure_ball #end");
        this.remappedParsedItemStacks.put("lure_ball", "#pokeball lure_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:luxury_ball", "#pokeball luxury_ball #end");
        this.remappedParsedItemStacks.put("luxury_ball", "#pokeball luxury_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:master_ball", "#pokeball master_ball #end");
        this.remappedParsedItemStacks.put("master_ball", "#pokeball master_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:moon_ball", "#pokeball moon_ball #end");
        this.remappedParsedItemStacks.put("moon_ball", "#pokeball moon_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:nest_ball", "#pokeball nest_ball #end");
        this.remappedParsedItemStacks.put("nest_ball", "#pokeball nest_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:net_ball", "#pokeball net_ball #end");
        this.remappedParsedItemStacks.put("net_ball", "#pokeball net_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:park_ball", "#pokeball park_ball #end");
        this.remappedParsedItemStacks.put("park_ball", "#pokeball park_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:poke_ball", "#pokeball poke_ball #end");
        this.remappedParsedItemStacks.put("poke_ball", "#pokeball poke_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:premier_ball", "#pokeball premier_ball #end");
        this.remappedParsedItemStacks.put("premier_ball", "#pokeball premier_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:quick_ball", "#pokeball quick_ball #end");
        this.remappedParsedItemStacks.put("quick_ball", "#pokeball quick_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:repeat_ball", "#pokeball repeat_ball #end");
        this.remappedParsedItemStacks.put("repeat_ball", "#pokeball repeat_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:safari_ball", "#pokeball safari_ball #end");
        this.remappedParsedItemStacks.put("safari_ball", "#pokeball safari_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:sport_ball", "#pokeball sport_ball #end");
        this.remappedParsedItemStacks.put("sport_ball", "#pokeball sport_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:timer_ball", "#pokeball timer_ball #end");
        this.remappedParsedItemStacks.put("timer_ball", "#pokeball timer_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:ultra_ball", "#pokeball ultra_ball #end");
        this.remappedParsedItemStacks.put("ultra_ball", "#pokeball ultra_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:ancient_poke_ball", "#pokeball ancient_poke_ball #end");
        this.remappedParsedItemStacks.put("ancient_poke_ball", "#pokeball ancient_poke_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:ancient_great_ball", "#pokeball ancient_great_ball #end");
        this.remappedParsedItemStacks.put("ancient_great_ball", "#pokeball ancient_great_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:ancient_ultra_ball", "#pokeball ancient_ultra_ball #end");
        this.remappedParsedItemStacks.put("ancient_ultra_ball", "#pokeball ancient_ultra_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:ancient_heavy_ball", "#pokeball ancient_heavy_ball #end");
        this.remappedParsedItemStacks.put("ancient_heavy_ball", "#pokeball ancient_heavy_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:leaden_ball", "#pokeball leaden_ball #end");
        this.remappedParsedItemStacks.put("leaden_ball", "#pokeball leaden_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:gigaton_ball", "#pokeball gigaton_ball #end");
        this.remappedParsedItemStacks.put("gigaton_ball", "#pokeball gigaton_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:feather_ball", "#pokeball feather_ball #end");
        this.remappedParsedItemStacks.put("feather_ball", "#pokeball feather_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:wing_ball", "#pokeball wing_ball #end");
        this.remappedParsedItemStacks.put("wing_ball", "#pokeball wing_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:jet_ball", "#pokeball jet_ball #end");
        this.remappedParsedItemStacks.put("jet_ball", "#pokeball jet_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:origin_ball", "#pokeball origin_ball #end");
        this.remappedParsedItemStacks.put("origin_ball", "#pokeball origin_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:strange_ball", "#pokeball strange_ball #end");
        this.remappedParsedItemStacks.put("strange_ball", "#pokeball strange_ball #end");
        this.remappedParsedItemStacks.put("pixelmon:christmas_ball", "#pokeball christmas_ball #end");
        this.remappedParsedItemStacks.put("christmas_ball", "#pokeball christmas_ball #end");
    }

    /**
     * @return the configured thread count. A value of zero or less means that Atlantis chooses the count.
     */
    public int getThreads() {
        return this.threads;
    }

    /**
     * Sets the thread count.
     *
     * @param threads the thread count. A value of zero or less means that Atlantis chooses the count.
     */
    public void setThreads(int threads) {
        this.threads = threads;
    }

    /**
     * @return {@code true} if files save automatically and asynchronously
     */
    public boolean isUseAsyncAutosaver() {
        return this.useAsyncAutosaver;
    }

    /**
     * Sets if files save automatically and asynchronously.
     *
     * @param useAsyncAutosaver {@code true} to use the async autosaver
     */
    public void setUseAsyncAutosaver(boolean useAsyncAutosaver) {
        this.useAsyncAutosaver = useAsyncAutosaver;
    }

    /**
     * @return the mode that decides when cached player data is evicted
     */
    public EvictionMode getPlayerDataEvictionAlgorithm() {
        return this.playerDataEvictionAlgorithm;
    }

    /**
     * Sets the mode that decides when cached player data is evicted.
     *
     * @param playerDataEvictionAlgorithm the eviction mode
     */
    public void setPlayerDataEvictionAlgorithm(EvictionMode playerDataEvictionAlgorithm) {
        this.playerDataEvictionAlgorithm = playerDataEvictionAlgorithm;
    }

    /**
     * @return the time between async autosaves, in seconds
     */
    public long getAsyncSaveDelaySeconds() {
        return this.asyncSaveDelaySeconds;
    }

    /**
     * Sets the time between async autosaves.
     *
     * @param asyncSaveDelaySeconds the time in seconds
     */
    public void setAsyncSaveDelaySeconds(long asyncSaveDelaySeconds) {
        this.asyncSaveDelaySeconds = asyncSaveDelaySeconds;
    }

    /**
     * @return the delay in milliseconds
     */
    public long getDataSaveDelay() {
        return this.dataSaveDelay;
    }

    /**
     * Sets the delay between each file save.
     *
     * @param dataSaveDelay the delay in milliseconds
     */
    public void setDataSaveDelay(long dataSaveDelay) {
        this.dataSaveDelay = dataSaveDelay;
    }

    /**
     * @return how long the server waits for data to save when it stops, in seconds
     */
    public long getShutdownSaveTimeout() {
        return this.shutdownSaveTimeout;
    }

    /**
     * Sets how long the server waits for data to save when it stops.
     *
     * @param shutdownSaveTimeout the time in seconds
     */
    public void setShutdownSaveTimeout(long shutdownSaveTimeout) {
        this.shutdownSaveTimeout = shutdownSaveTimeout;
    }

    /**
     * @return the delay in milliseconds
     */
    public long getScheduledTaskDelay() {
        return this.scheduledTaskDelay;
    }

    /**
     * Sets the delay between each attempt to run config scheduled tasks.
     *
     * @param scheduledTaskDelay the delay in milliseconds
     */
    public void setScheduledTaskDelay(long scheduledTaskDelay) {
        this.scheduledTaskDelay = scheduledTaskDelay;
    }

    /**
     * @return the delay in milliseconds
     */
    public long getDoubleClickDelay() {
        return this.doubleClickDelay;
    }

    /**
     * Sets the maximum time between two clicks on a page that count as a double click.
     *
     * @param doubleClickDelay the delay in milliseconds
     */
    public void setDoubleClickDelay(long doubleClickDelay) {
        this.doubleClickDelay = doubleClickDelay;
    }

    /**
     * @return the time until a cached player skin is fetched from Mojang again, in seconds
     */
    public long getSkinLookupRetrySeconds() {
        return this.skinLookupRetrySeconds;
    }

    /**
     * Sets the time until a cached player skin is fetched from Mojang again.
     *
     * @param skinLookupRetrySeconds the time in seconds
     */
    public void setSkinLookupRetrySeconds(long skinLookupRetrySeconds) {
        this.skinLookupRetrySeconds = skinLookupRetrySeconds;
    }

    /**
     * @return the time until a skin that could not be found is looked up again, in seconds
     */
    public long getMissingSkinRetrySeconds() {
        return this.missingSkinRetrySeconds;
    }

    /**
     * Sets the time until a skin that could not be found is looked up again.
     *
     * @param missingSkinRetrySeconds the time in seconds
     */
    public void setMissingSkinRetrySeconds(long missingSkinRetrySeconds) {
        this.missingSkinRetrySeconds = missingSkinRetrySeconds;
    }

    /**
     * @return the time until a leaderboard stops waiting for data, in seconds
     */
    public long getLeaderboardGetDataTimeoutSeconds() {
        return this.leaderboardGetDataTimeoutSeconds;
    }

    /**
     * Sets the time until a leaderboard stops waiting for data.
     *
     * @param leaderboardGetDataTimeoutSeconds the time in seconds
     */
    public void setLeaderboardGetDataTimeoutSeconds(long leaderboardGetDataTimeoutSeconds) {
        this.leaderboardGetDataTimeoutSeconds = leaderboardGetDataTimeoutSeconds;
    }

    /**
     * @return the time between automatic leaderboard recalculations, in seconds
     */
    public long getLeaderboardRecalculateGapSeconds() {
        return this.leaderboardRecalculateGapSeconds;
    }

    /**
     * Sets the time between automatic leaderboard recalculations.
     *
     * @param leaderboardRecalculateGapSeconds the time in seconds
     */
    public void setLeaderboardRecalculateGapSeconds(long leaderboardRecalculateGapSeconds) {
        this.leaderboardRecalculateGapSeconds = leaderboardRecalculateGapSeconds;
    }

    /**
     * @return {@code true} if leaderboards recalculate on multiple threads
     */
    public boolean isLeaderboardMultithreadedRecalculate() {
        return this.leaderboardMultithreadedRecalculate;
    }

    /**
     * Sets if leaderboards recalculate on multiple threads.
     *
     * @param leaderboardMultithreadedRecalculate {@code true} to use multiple threads
     */
    public void setLeaderboardMultithreadedRecalculate(boolean leaderboardMultithreadedRecalculate) {
        this.leaderboardMultithreadedRecalculate = leaderboardMultithreadedRecalculate;
    }

    /**
     * @return the priority for occasion event handlers that do not specify one
     */
    public UEvent.Priority getOccasionsDefaultEventHandlerPriority() {
        return this.occasionsDefaultEventHandlerPriority;
    }

    /**
     * Sets the priority for occasion event handlers that do not specify one.
     *
     * @param occasionsDefaultEventHandlerPriority the default priority
     */
    public void setOccasionsDefaultEventHandlerPriority(UEvent.Priority occasionsDefaultEventHandlerPriority) {
        this.occasionsDefaultEventHandlerPriority = occasionsDefaultEventHandlerPriority;
    }

    /**
     * @return the level at which load messages are logged
     */
    public AtlantisLogger.Severity getLogLoadMessages() {
        return this.logLoadMessages;
    }

    /**
     * Sets the level at which load messages are logged.
     *
     * @param logLoadMessages the level, or {@link AtlantisLogger.Severity#NONE} to log nothing
     */
    public void setLogLoadMessages(AtlantisLogger.Severity logLoadMessages) {
        this.logLoadMessages = logLoadMessages;
    }

    /**
     * @return the level at which intercepted packets are logged
     */
    public AtlantisLogger.Severity getLogPackets() {
        return this.logPackets;
    }

    /**
     * Sets the level at which intercepted packets are logged.
     *
     * @param logPackets the level, or {@link AtlantisLogger.Severity#NONE} to log nothing
     */
    public void setLogPackets(AtlantisLogger.Severity logPackets) {
        this.logPackets = logPackets;
    }

    /**
     * @return {@code true} if a registered placeholder API processes the text in pages
     */
    public boolean isUsePlaceholdersInPages() {
        return this.usePlaceholdersInPages;
    }

    /**
     * Sets if a registered placeholder API processes the text in pages.
     *
     * @param usePlaceholdersInPages {@code true} to use placeholders in pages
     */
    public void setUsePlaceholdersInPages(boolean usePlaceholdersInPages) {
        this.usePlaceholdersInPages = usePlaceholdersInPages;
    }

    /**
     * Sets if Atlantis sends a public broadcast when Water joins.
     *
     * @param atlantisPublicMessage {@code true} to send the broadcast
     */
    public void setAtlantisPublicMessage(boolean atlantisPublicMessage) {
        this.atlantisPublicMessage = atlantisPublicMessage;
    }

    /**
     * @return {@code true} if Atlantis sends a public broadcast when Water joins
     */
    public boolean isAtlantisPublicMessage() {
        return this.atlantisPublicMessage;
    }

    /**
     * Sets if Atlantis checks Fabric mods, addons and the mods in {@link #getUpdateUrls()} for updates.
     *
     * @param versionCheck {@code true} to check for updates
     */
    public void setVersionCheck(boolean versionCheck) {
        this.versionCheck = versionCheck;
    }

    /**
     * @return {@code true} if Atlantis checks Fabric mods, addons and the mods in {@link #getUpdateUrls()} for updates
     */
    public boolean isVersionCheck() {
        return this.versionCheck;
    }

    /**
     * Sets the URLs of update files by mod ID. They replace the URLs that the mods declare.
     *
     * @param updateUrls the URLs of update files in NeoForge's format by mod ID
     */
    public void setUpdateUrls(Map<String, String> updateUrls) {
        this.updateUrls = updateUrls;
    }

    /**
     * @return the URLs of update files in NeoForge's format by mod ID, which replace the URLs that the mods declare
     */
    public Map<String, String> getUpdateUrls() {
        return this.updateUrls == null ? Map.of() : this.updateUrls;
    }

    /**
     * Sets if Trident may hotswap, reload, load and unload addons at runtime.
     *
     * @param tridentHotswapEnabled {@code true} to allow the runtime changes
     */
    public void setTridentHotswapEnabled(boolean tridentHotswapEnabled) {
        this.tridentHotswapEnabled = tridentHotswapEnabled;
    }

    /**
     * @return {@code true} if Trident may hotswap, reload, load and unload addons at runtime. The system property
     *     {@code atlantis.trident.hotswap.enabled} overrides the setting.
     */
    public boolean isTridentHotswapEnabled() {
        return Settings.booleanOverride("trident.hotswap.enabled", this.tridentHotswapEnabled);
    }

    /**
     * Sets if Trident attaches the Atlantis agent with a helper process.
     *
     * @param tridentHotswapAttach {@code true} to attach the agent
     */
    public void setTridentHotswapAttach(boolean tridentHotswapAttach) {
        this.tridentHotswapAttach = tridentHotswapAttach;
    }

    /**
     * @return {@code true} if Trident attaches the Atlantis agent with a helper process when it was not given at
     *     launch. The system property {@code atlantis.trident.hotswap.attach} overrides the setting.
     */
    public boolean isTridentHotswapAttach() {
        return Settings.booleanOverride("trident.hotswap.attach", this.tridentHotswapAttach);
    }

    /**
     * Sets when Trident watches the addon directory and the dev addon for changes.
     *
     * @param tridentWatch when to watch
     */
    public void setTridentWatch(TridentWatch tridentWatch) {
        this.tridentWatch = tridentWatch;
    }

    /**
     * @return when Trident watches the addon directory and the dev addon for changes, as set in the file
     */
    public TridentWatch getTridentWatch() {
        return this.tridentWatch == null ? TridentWatch.AUTO : this.tridentWatch;
    }

    /**
     * @return {@code true} if Trident watches the addon directory and the dev addon for changes. The system property
     *     {@code atlantis.trident.watch} overrides the setting. {@link TridentWatch#AUTO} watches only when the
     *     {@code atlantis.trident.dev} system property is set.
     */
    public boolean isTridentWatch() {
        return Settings.booleanOverride("trident.watch", switch (this.getTridentWatch()) {
            case ON -> true;
            case OFF -> false;
            case AUTO -> {
                var dev = System.getProperty("atlantis.trident.dev");
                yield dev != null && !dev.isBlank();
            }
        });
    }

    /**
     * Sets what Trident does when the watcher sees a changed addon.
     *
     * @param tridentWatchAction the action
     */
    public void setTridentWatchAction(TridentWatchAction tridentWatchAction) {
        this.tridentWatchAction = tridentWatchAction;
    }

    /**
     * @return what Trident does when the watcher sees a changed addon. The system property
     *     {@code atlantis.trident.watch.action} overrides the setting. A value that is not an action is ignored.
     */
    public TridentWatchAction getTridentWatchAction() {
        var fallback = this.tridentWatchAction == null ? TridentWatchAction.HOTSWAP : this.tridentWatchAction;
        var override = System.getProperty(SYSTEM_PROPERTY_PREFIX + "trident.watch.action");
        if (override == null || override.isBlank()) {
            return fallback;
        }

        for (var action : TridentWatchAction.values()) {
            if (action.name().equalsIgnoreCase(override.trim())) {
                return action;
            }
        }

        return fallback;
    }

    /**
     * Sets if a reinitialize or reload replays the login event of each online player to the addon.
     *
     * @param tridentReloadReplayLogins {@code true} to replay the login events
     */
    public void setTridentReloadReplayLogins(boolean tridentReloadReplayLogins) {
        this.tridentReloadReplayLogins = tridentReloadReplayLogins;
    }

    /**
     * @return {@code true} if a reinitialize or reload replays the login event of each online player to the addon. The
     *     system property {@code atlantis.trident.reload.replayLogins} overrides the setting.
     */
    public boolean isTridentReloadReplayLogins() {
        return Settings.booleanOverride("trident.reload.replayLogins", this.tridentReloadReplayLogins);
    }

    /**
     * Sets if Atlantis refuses to open a world while content of an installed addon can be missing.
     *
     * @param tridentRequireAllAddons {@code true} to refuse
     */
    public void setTridentRequireAllAddons(boolean tridentRequireAllAddons) {
        this.tridentRequireAllAddons = tridentRequireAllAddons;
    }

    /**
     * @return {@code true} if Atlantis refuses to open a world while content of an installed addon can be missing, as
     *     {@link WorldGuard} decides. The system property {@code atlantis.trident.requireAllAddons} overrides the
     *     setting.
     */
    public boolean isTridentRequireAllAddons() {
        return Settings.booleanOverride("trident.requireAllAddons", this.tridentRequireAllAddons);
    }

    /**
     * Sets if extra data is removed after a schematic is prepared for placement.
     *
     * @param cleanSchematicsAfterPrepare {@code true} to remove the extra data
     */
    public void setCleanSchematicsAfterPrepare(boolean cleanSchematicsAfterPrepare) {
        this.cleanSchematicsAfterPrepare = cleanSchematicsAfterPrepare;
    }

    /**
     * @return {@code true} if extra data is removed after a schematic is prepared for placement
     */
    public boolean isCleanSchematicsAfterPrepare() {
        return this.cleanSchematicsAfterPrepare;
    }

    /**
     * Sets if schematics placed with {@code /atlantis schematic} ignore air blocks.
     *
     * @param schematicIgnoreAir {@code true} to ignore air blocks
     */
    public void setSchematicIgnoreAir(boolean schematicIgnoreAir) {
        this.schematicIgnoreAir = schematicIgnoreAir;
    }

    /**
     * @return {@code true} if schematics placed with {@code /atlantis schematic} ignore air blocks
     */
    public boolean isSchematicIgnoreAir() {
        return this.schematicIgnoreAir;
    }

    /**
     * Sets if schematics placed with {@code /atlantis schematic} use async placement.
     *
     * @param schematicAsync {@code true} to use async placement
     */
    public void setSchematicAsync(boolean schematicAsync) {
        this.schematicAsync = schematicAsync;
    }

    /**
     * @return {@code true} if schematics placed with {@code /atlantis schematic} use async placement
     */
    public boolean isSchematicAsync() {
        return this.schematicAsync;
    }

    /**
     * Sets the number of blocks to place in each schematic placement step.
     *
     * @param schematicBlocksPerStep the number of blocks
     */
    public void setSchematicBlocksPerStep(int schematicBlocksPerStep) {
        this.schematicBlocksPerStep = schematicBlocksPerStep;
    }

    /**
     * @return the number of blocks to place in each schematic placement step
     */
    public int getSchematicBlocksPerStep() {
        return this.schematicBlocksPerStep;
    }

    /**
     * Sets the number of ticks in each schematic placement step.
     *
     * @param schematicTicksPerStep the number of ticks
     */
    public void setSchematicTicksPerStep(int schematicTicksPerStep) {
        this.schematicTicksPerStep = schematicTicksPerStep;
    }

    /**
     * @return the number of ticks in each schematic placement step
     */
    public int getSchematicTicksPerStep() {
        return this.schematicTicksPerStep;
    }

    /**
     * Sets the number of schematic placements that {@code /atlantis undo} keeps in history.
     *
     * @param schematicHistoryDepth the number of placements
     */
    public void setSchematicHistoryDepth(int schematicHistoryDepth) {
        this.schematicHistoryDepth = schematicHistoryDepth;
    }

    /**
     * @return the number of schematic placements that {@code /atlantis undo} keeps in history
     */
    public int getSchematicHistoryDepth() {
        return this.schematicHistoryDepth;
    }

    /**
     * Sets if Atlantis creates an example Atlantis level at a start without any level in {@code levels.json}.
     *
     * @param createDefaultAtlantisLevel {@code true} to create the example level
     */
    public void setCreateDefaultAtlantisLevel(boolean createDefaultAtlantisLevel) {
        this.createDefaultAtlantisLevel = createDefaultAtlantisLevel;
    }

    /**
     * @return {@code true} if Atlantis creates an example Atlantis level at a start without any level in {@code levels.json}
     */
    public boolean isCreateDefaultAtlantisLevel() {
        return this.createDefaultAtlantisLevel;
    }

    /**
     * Sets if runtime levels can be created.
     *
     * @param runtimeLevelsEnabled {@code true} to allow runtime levels
     */
    public void setRuntimeLevelsEnabled(boolean runtimeLevelsEnabled) {
        this.runtimeLevelsEnabled = runtimeLevelsEnabled;
    }

    /**
     * Checks if runtime levels can be created.
     *
     * @return {@code true} if runtime levels can be created
     */
    public boolean isRuntimeLevelsEnabled() {
        return this.runtimeLevelsEnabled;
    }

    /**
     * Sets the maximum number of runtime levels.
     *
     * @param runtimeLevelsMax the maximum number of runtime levels that can exist at the same time
     */
    public void setRuntimeLevelsMax(int runtimeLevelsMax) {
        this.runtimeLevelsMax = runtimeLevelsMax;
    }

    /**
     * Gets the maximum number of runtime levels.
     *
     * @return the maximum number of runtime levels that can exist at the same time
     */
    public int getRuntimeLevelsMax() {
        return this.runtimeLevelsMax;
    }

    /**
     * Sets how long a removed runtime level is remembered.
     *
     * @param runtimeLevelsRemovedKeyRetentionDays the number of days
     */
    public void setRuntimeLevelsRemovedKeyRetentionDays(int runtimeLevelsRemovedKeyRetentionDays) {
        this.runtimeLevelsRemovedKeyRetentionDays = runtimeLevelsRemovedKeyRetentionDays;
    }

    /**
     * Gets how long a removed runtime level is remembered.
     *
     * @return the number of days
     */
    public int getRuntimeLevelsRemovedKeyRetentionDays() {
        return this.runtimeLevelsRemovedKeyRetentionDays;
    }

    /**
     * Sets how many ticks a removed runtime level can take to unload its chunks.
     *
     * @param runtimeLevelsDrainTimeoutTicks the number of ticks
     */
    public void setRuntimeLevelsDrainTimeoutTicks(int runtimeLevelsDrainTimeoutTicks) {
        this.runtimeLevelsDrainTimeoutTicks = runtimeLevelsDrainTimeoutTicks;
    }

    /**
     * Gets how many ticks a removed runtime level can take to unload its chunks.
     *
     * @return the number of ticks
     */
    public int getRuntimeLevelsDrainTimeoutTicks() {
        return this.runtimeLevelsDrainTimeoutTicks;
    }

    /**
     * Sets the maximum number of entries in an archive for a runtime level.
     *
     * @param runtimeLevelsArchiveMaxEntries the maximum number of entries
     */
    public void setRuntimeLevelsArchiveMaxEntries(int runtimeLevelsArchiveMaxEntries) {
        this.runtimeLevelsArchiveMaxEntries = runtimeLevelsArchiveMaxEntries;
    }

    /**
     * Gets the maximum number of entries in an archive for a runtime level.
     *
     * @return the maximum number of entries
     */
    public int getRuntimeLevelsArchiveMaxEntries() {
        return this.runtimeLevelsArchiveMaxEntries;
    }

    /**
     * Sets the maximum number of bytes that an archive for a runtime level can extract to.
     *
     * @param runtimeLevelsArchiveMaxBytes the maximum number of bytes
     */
    public void setRuntimeLevelsArchiveMaxBytes(long runtimeLevelsArchiveMaxBytes) {
        this.runtimeLevelsArchiveMaxBytes = runtimeLevelsArchiveMaxBytes;
    }

    /**
     * Gets the maximum number of bytes that an archive for a runtime level can extract to.
     *
     * @return the maximum number of bytes
     */
    public long getRuntimeLevelsArchiveMaxBytes() {
        return this.runtimeLevelsArchiveMaxBytes;
    }

    /**
     * Sets the default chunk cap of an in-memory runtime level.
     *
     * @param runtimeLevelsMemoryDefaultChunkCap the maximum number of chunks in memory
     */
    public void setRuntimeLevelsMemoryDefaultChunkCap(int runtimeLevelsMemoryDefaultChunkCap) {
        this.runtimeLevelsMemoryDefaultChunkCap = runtimeLevelsMemoryDefaultChunkCap;
    }

    /**
     * Gets the default chunk cap of an in-memory runtime level.
     *
     * @return the maximum number of chunks in memory
     */
    public int getRuntimeLevelsMemoryDefaultChunkCap() {
        return this.runtimeLevelsMemoryDefaultChunkCap;
    }

    /**
     * Sets if runtime levels can add dimension types while the server runs.
     *
     * @param runtimeDimensionTypesEnabled {@code true} to allow runtime dimension types
     */
    public void setRuntimeDimensionTypesEnabled(boolean runtimeDimensionTypesEnabled) {
        this.runtimeDimensionTypesEnabled = runtimeDimensionTypesEnabled;
    }

    /**
     * Checks if runtime levels can add dimension types while the server runs.
     *
     * @return {@code true} if runtime dimension types are allowed
     */
    public boolean isRuntimeDimensionTypesEnabled() {
        return this.runtimeDimensionTypesEnabled;
    }

    /**
     * Sets the cooldown between two reconfigurations of a player.
     *
     * @param runtimeDimensionTypesCooldownSeconds the cooldown in seconds
     */
    public void setRuntimeDimensionTypesCooldownSeconds(int runtimeDimensionTypesCooldownSeconds) {
        this.runtimeDimensionTypesCooldownSeconds = runtimeDimensionTypesCooldownSeconds;
    }

    /**
     * Gets the cooldown between two reconfigurations of a player.
     *
     * @return the cooldown in seconds
     */
    public int getRuntimeDimensionTypesCooldownSeconds() {
        return this.runtimeDimensionTypesCooldownSeconds;
    }

    /**
     * Sets how long Atlantis waits for a reconfigured player to finish configuration.
     *
     * @param runtimeDimensionTypesConfigurationTimeoutSeconds the time in seconds
     */
    public void setRuntimeDimensionTypesConfigurationTimeoutSeconds(int runtimeDimensionTypesConfigurationTimeoutSeconds) {
        this.runtimeDimensionTypesConfigurationTimeoutSeconds = runtimeDimensionTypesConfigurationTimeoutSeconds;
    }

    /**
     * Gets how long Atlantis waits for a reconfigured player to finish configuration.
     *
     * @return the time in seconds
     */
    public int getRuntimeDimensionTypesConfigurationTimeoutSeconds() {
        return this.runtimeDimensionTypesConfigurationTimeoutSeconds;
    }

    /**
     * Changes the time of each second that the server can use to decode the messages that one player sends to addons.
     *
     * @param networkDecodeMillisPerSecond the time in milliseconds
     */
    public void setNetworkDecodeMillisPerSecond(int networkDecodeMillisPerSecond) {
        this.networkDecodeMillisPerSecond = networkDecodeMillisPerSecond;
    }

    /**
     * @return the time of each second that the server can use to decode the messages that one player sends to addons, in
     *     milliseconds, from 5 to 500
     */
    public int getNetworkDecodeMillisPerSecond() {
        return Math.clamp(this.networkDecodeMillisPerSecond, 5, 500);
    }

    /**
     * Changes the time that the server can use at once to decode the messages that one player sends to addons.
     *
     * @param networkDecodeBurstMillis the time in milliseconds
     */
    public void setNetworkDecodeBurstMillis(int networkDecodeBurstMillis) {
        this.networkDecodeBurstMillis = networkDecodeBurstMillis;
    }

    /**
     * @return the time that the server can use at once to decode the messages that one player sends to addons, in
     *     milliseconds, from 100 to 10000
     */
    public int getNetworkDecodeBurstMillis() {
        return Math.clamp(this.networkDecodeBurstMillis, 100, 10_000);
    }

    /**
     * Changes the time that the server can use to decode one message that a player sends to an addon.
     *
     * @param networkDecodeMessageMillis the time in milliseconds
     */
    public void setNetworkDecodeMessageMillis(int networkDecodeMessageMillis) {
        this.networkDecodeMessageMillis = networkDecodeMessageMillis;
    }

    /**
     * @return the time that the server can use to decode one message that a player sends to an addon, in milliseconds,
     *     from 20 to {@link #getNetworkDecodeBurstMillis()}
     */
    public int getNetworkDecodeMessageMillis() {
        return Math.clamp(this.networkDecodeMessageMillis, 20, this.getNetworkDecodeBurstMillis());
    }

    /**
     * Changes the time of each second that the server can use to read the item stacks in the inventory clicks of one player.
     *
     * @param networkItemPacketMillisPerSecond the time in milliseconds, or {@code 0} for no limit
     */
    public void setNetworkItemPacketMillisPerSecond(int networkItemPacketMillisPerSecond) {
        this.networkItemPacketMillisPerSecond = networkItemPacketMillisPerSecond;
    }

    /**
     * @return the time of each second that the server can use to read the item stacks in the inventory clicks of one player,
     *     in milliseconds, from 20 to 1 000, or {@code 0} if there is no limit
     */
    public int getNetworkItemPacketMillisPerSecond() {
        return this.networkItemPacketMillisPerSecond <= 0 ? 0 : Math.clamp(this.networkItemPacketMillisPerSecond, 20, 1_000);
    }

    /**
     * Sets if the mod ID of a data type is put before its database table names.
     *
     * @param modIdPrefixOnTableNames {@code true} to add the prefix
     */
    public void setModIdPrefixOnTableNames(boolean modIdPrefixOnTableNames) {
        this.modIdPrefixOnTableNames = modIdPrefixOnTableNames;
    }

    /**
     * @return {@code true} if the mod ID of a data type is put before its database table names
     */
    public boolean isModIdPrefixOnTableNames() {
        return this.modIdPrefixOnTableNames;
    }

    /**
     * Sets the database schema that every mod uses instead of its mod ID.
     *
     * @param globalDatabaseSchemaOverride the schema name, or an empty string for no override
     */
    public void setGlobalDatabaseSchemaOverride(String globalDatabaseSchemaOverride) {
        this.globalDatabaseSchemaOverride = globalDatabaseSchemaOverride;
    }

    /**
     * @return the database schema that every mod uses instead of its mod ID, or an empty string for no override
     */
    public String getGlobalDatabaseSchemaOverride() {
        return this.globalDatabaseSchemaOverride;
    }

    /**
     * Sets if missing player login and logout callbacks log a warning.
     *
     * @param warnForMissingCallbacks {@code true} to log a warning
     */
    public void setWarnForMissingCallbacks(boolean warnForMissingCallbacks) {
        this.warnForMissingCallbacks = warnForMissingCallbacks;
    }

    /**
     * @return {@code true} if missing player login and logout callbacks log a warning
     */
    public boolean isWarnForMissingCallbacks() {
        return this.warnForMissingCallbacks;
    }

    /**
     * @return {@link AtlantisLogger.Severity#WARN} if {@link #isWarnForMissingCallbacks()} is {@code true},
     *     otherwise {@link AtlantisLogger.Severity#DEBUG}
     */
    public AtlantisLogger.Severity getMissingCallbacksSeverity() {
        return this.warnForMissingCallbacks ? AtlantisLogger.Severity.WARN : AtlantisLogger.Severity.DEBUG;
    }

    /**
     * @return the time to wait for Redis acknowledgements before syncing continues, in milliseconds
     */
    public long getRedisAckMilliseconds() {
        return this.redisAckMilliseconds;
    }

    /**
     * Sets the time to wait for Redis acknowledgements before syncing continues.
     *
     * @param redisAckMilliseconds the time in milliseconds
     */
    public void setRedisAckMilliseconds(long redisAckMilliseconds) {
        this.redisAckMilliseconds = redisAckMilliseconds;
    }

    /**
     * @return {@code true} if Redis connections use SSL
     */
    public boolean isRedisSSL() {
        return this.redisSSL;
    }

    /**
     * Sets if Redis connections use SSL.
     *
     * @param redisSSL {@code true} to use SSL
     */
    public void setRedisSSL(boolean redisSSL) {
        this.redisSSL = redisSSL;
    }

    /**
     * @return the default number of connections in a database connection pool
     */
    public int getDefaultDatabaseConnections() {
        return this.defaultDatabaseConnections;
    }

    /**
     * Sets the default number of connections in a database connection pool.
     *
     * @param defaultDatabaseConnections the number of connections
     */
    public void setDefaultDatabaseConnections(int defaultDatabaseConnections) {
        this.defaultDatabaseConnections = defaultDatabaseConnections;
    }

    /**
     * Sets the HikariCP database properties.
     *
     * @param hikariProperties the property names mapped to their values
     */
    public void setHikariProperties(Map<String, String> hikariProperties) {
        this.hikariProperties = hikariProperties;
    }

    /**
     * @return the HikariCP property names mapped to their values
     */
    public Map<String, String> getHikariProperties() {
        return this.hikariProperties;
    }

    /**
     * Sets the remaps for default database names.
     *
     * @param remappedDatabaseNames the default names mapped to the names to use
     */
    public void setRemappedDatabaseNames(Map<String, String> remappedDatabaseNames) {
        this.remappedDatabaseNames = remappedDatabaseNames;
    }

    /**
     * @return the default database names mapped to the names to use
     */
    public Map<String, String> getRemappedDatabaseNames() {
        return this.remappedDatabaseNames;
    }

    /**
     * @param value the default database name, normally a mod ID
     * @return the global schema override if one is set, otherwise the remapped name or the value itself
     */
    public String getDatabaseName(String value) {
        return this.globalDatabaseSchemaOverride.isEmpty() ? this.remappedDatabaseNames.getOrDefault(value, value) : this.globalDatabaseSchemaOverride;
    }

    /**
     * Sets the remaps for parsed item stacks.
     *
     * @param remappedParsedItemStacks the item strings mapped to their replacements
     */
    public void setRemappedParsedItemStacks(Map<String, String> remappedParsedItemStacks) {
        this.remappedParsedItemStacks = remappedParsedItemStacks;
    }

    /**
     * @return the item strings mapped to their replacements
     */
    public Map<String, String> getRemappedParsedItemStacks() {
        return this.remappedParsedItemStacks;
    }

    /**
     * @return the remapped item string, or the item itself if it has no remapping
     */
    public String getParsedItemStack(String item) {
        return this.remappedParsedItemStacks.getOrDefault(item, item);
    }

    /**
     * Sets the pinned decoration items of the page decorator.
     *
     * @param pinnedDecorations the pinned items
     */
    public void setPinnedDecorations(List<ConfigurableItemStack> pinnedDecorations) {
        this.pinnedDecorations = pinnedDecorations;
        this.parsedPinnedDecorations = null;
    }

    /**
     * @return the pinned decoration items of the page decorator
     */
    public List<ConfigurableItemStack> getPinnedDecorations() {
        return this.pinnedDecorations;
    }

    /**
     * Parses the pinned decorations once and caches the result until the next {@link #save()} or
     * {@link #setPinnedDecorations}. Empty entries and air are left out.
     */
    public List<Item> getParsedPinnedDecorations() {
        if (this.parsedPinnedDecorations == null) {
            var parsed = new ArrayList<Item>();
            for (var stack : this.getPinnedDecorations()) {
                if (stack != null) {
                    var item = stack.item();
                    if (item != null && item != Items.AIR) {
                        parsed.add(item);
                    }
                }
            }

            this.parsedPinnedDecorations = parsed;
        }
        return this.parsedPinnedDecorations;
    }

    /**
     * Clears the cached result of {@link #getParsedPinnedDecorations()}, then saves the settings.
     */
    @Override
    public void save() {
        this.parsedPinnedDecorations = null;
        Configuration.super.save();
    }

    /**
     * @return the loaded settings, or the defaults if the config is not loaded yet
     */
    public static Settings get() {
        return Atlantis.CONFIG.orElse(Settings.class, Settings.DEFAULTS);
    }

    /**
     * Reads a boolean setting from the system property {@code atlantis.<key>}.
     *
     * @param key the key of the setting, without the {@code atlantis.} prefix
     * @param fallback the value to use if the system property is not set
     * @return the value of the system property, or the fallback if it is not set
     */
    private static boolean booleanOverride(String key, boolean fallback) {
        var override = System.getProperty(SYSTEM_PROPERTY_PREFIX + key);
        if (override == null || override.isBlank()) {
            return fallback;
        }
        return Boolean.parseBoolean(override.trim());
    }

    /**
     * Decides when Trident watches the addon directory and the dev addon for changes.
     */
    public enum TridentWatch {

        AUTO,
        ON,
        OFF,
        ;
    }

    /**
     * Decides what Trident does when the watcher sees a changed addon.
     */
    public enum TridentWatchAction {

        HOTSWAP,
        RELOAD,
        NOTIFY,
        ;
    }

    /**
     * Decides when cached player data is evicted as players join and leave.
     */
    public enum EvictionMode {

        NEVER,
        DATABASE,
        ALWAYS,
        ;

        /**
         * @return {@code true} if the config's cached player data is evicted when players join and leave. Never for a
         *     storage that cannot read evicted data back.
         */
        public boolean passes(Config<?> config) {
            if (!config.storage().canReadBack()) {
                return false;
            }
            return switch (this) {
                case ALWAYS -> true;
                case DATABASE -> config.storage() instanceof Database;
                default -> false;
            };
        }
    }
}
