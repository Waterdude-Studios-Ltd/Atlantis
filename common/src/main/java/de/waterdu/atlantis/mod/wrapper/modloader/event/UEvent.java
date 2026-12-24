package de.waterdu.atlantis.mod.wrapper.modloader.event;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.impl.common.event.entity.ActuallyHurtEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.entity.EntityJoinLevelEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.entity.InteractEntityEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.entity.PlayerEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.entity.VillagerTradeEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.item.ItemNameEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.item.LootTableEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.item.PlayerDestroyItemEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.level.BlockEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.level.DimensionTypeReconfigureEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.level.RuntimeLevelEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.meta.ConfigEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.meta.GatherTypeAdaptersEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.meta.LeaderboardEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.meta.PageEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.meta.RegisterModExtensionsEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.meta.SetPlaceholderProviderEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.network.PacketInterceptEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.player.ChatEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.player.CommandEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.HeldItemEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.NicknameEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.RecallEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.SendOutEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.SpawnEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.battle.BattleEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.battle.FaintEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.battle.MegaEvolveEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.growth.EggHatchEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.growth.EvolveEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.growth.ExperienceGainEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.growth.FriendshipEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.growth.LevelUpEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.ownership.CaptureEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.ownership.ReceivedEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.ownership.ReleaseEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.ownership.StarterChosenEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.ownership.TradeEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.registry.RegistryInjectEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.server.ServerLifecycleEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.server.ServerTickEventPayload;
import de.waterdu.atlantis.mod.object.ModObject;
import de.waterdu.atlantis.mod.object.ModObjectKey;
import de.waterdu.atlantis.mod.wrapper.IllegalDereferenceException;
import de.waterdu.atlantis.mod.wrapper.ModWrapper;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.world.InteractionResult;

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Defines a loader-neutral event. The constants are the keys of all Atlantis events. Get an event with
 * {@code Mods.modLoader().event(KEY)}.
 *
 * @param <Payload> the type of the event payload
 */
public abstract class UEvent<Payload extends EventPayload> extends ModWrapper<Payload> {

    public static final Key<UEvent<ActuallyHurtEventPayload>> ACTUALLY_HURT = Key.of(Atlantis.ID, "event/actually_hurt");
    public static final Key<UEvent<EntityJoinLevelEventPayload>> ENTITY_JOIN_LEVEL = Key.of(Atlantis.ID, "event/entity_join_level");
    public static final Key<UEvent<InteractEntityEventPayload>> PLAYER_INTERACT_ENTITY = Key.of(Atlantis.ID, "event/player_interact_entity");
    public static final Key<UEvent<VillagerTradeEventPayload.Pre>> VILLAGER_TRADE_PRE = Key.of(Atlantis.ID, "event/villager_trade/pre");
    public static final Key<UEvent<VillagerTradeEventPayload.Post>> VILLAGER_TRADE_POST = Key.of(Atlantis.ID, "event/villager_trade/post");
    public static final Key<UEvent<VillagerTradeEventPayload.XP>> VILLAGER_TRADE_XP = Key.of(Atlantis.ID, "event/villager_trade_xp");

    public static final Key<UEvent<ItemNameEventPayload>> ITEM_NAME = Key.of(Atlantis.ID, "event/item_name");
    public static final Key<UEvent<LootTableEventPayload.Pre>> LOOT_TABLE_PRE = Key.of(Atlantis.ID, "event/loot_table/pre");
    public static final Key<UEvent<LootTableEventPayload.Post>> LOOT_TABLE_POST = Key.of(Atlantis.ID, "event/loot_table/post");
    public static final Key<UEvent<PlayerDestroyItemEventPayload>> PLAYER_DESTROY_ITEM = Key.of(Atlantis.ID, "event/player_destroy_item");

    public static final Key<UEvent<BlockEventPayload.Place>> BLOCK_PLACE = Key.of(Atlantis.ID, "event/block/place");
    public static final Key<UEvent<BlockEventPayload.EntityDestroy>> ENTITY_DESTROY_BLOCK = Key.of(Atlantis.ID, "event/block/entity_destroy");
    public static final Key<UEvent<BlockEventPayload.AfterBreak>> AFTER_BLOCK_BREAK = Key.of(Atlantis.ID, "event/block/after_break");

    public static final Key<UEvent<RuntimeLevelEventPayload.Created>> RUNTIME_LEVEL_CREATED = Key.of(Atlantis.ID, "event/runtime_level/created");
    public static final Key<UEvent<RuntimeLevelEventPayload.Removing>> RUNTIME_LEVEL_REMOVING = Key.of(Atlantis.ID, "event/runtime_level/removing");
    public static final Key<UEvent<RuntimeLevelEventPayload.Removed>> RUNTIME_LEVEL_REMOVED = Key.of(Atlantis.ID, "event/runtime_level/removed");
    public static final Key<UEvent<RuntimeLevelEventPayload.CapReached>> RUNTIME_LEVEL_CAP_REACHED = Key.of(Atlantis.ID, "event/runtime_level/cap_reached");
    public static final Key<UEvent<DimensionTypeReconfigureEventPayload.Pre>> RUNTIME_LEVEL_RECONFIGURE_PRE = Key.of(Atlantis.ID, "event/runtime_level/reconfigure/pre");
    public static final Key<UEvent<DimensionTypeReconfigureEventPayload.Post>> RUNTIME_LEVEL_RECONFIGURE_POST = Key.of(Atlantis.ID, "event/runtime_level/reconfigure/post");

    public static final Key<UEvent<ConfigEventPayload.Register>> REGISTER_CONFIG = Key.of(Atlantis.ID, "event/register_config");
    public static final Key<UEvent<ConfigEventPayload.Read>> READ_CONFIG = Key.of(Atlantis.ID, "event/read_config");
    public static final Key<UEvent<ConfigEventPayload.Write>> WRITE_CONFIG = Key.of(Atlantis.ID, "event/write_config");
    public static final Key<UEvent<ConfigEventPayload.Delete>> DELETE_CONFIG = Key.of(Atlantis.ID, "event/delete_config");

    public static final Key<UEvent<GatherTypeAdaptersEventPayload>> GATHER_TYPE_ADAPTERS = Key.of(Atlantis.ID, "event/gather_type_adapters");

    public static final Key<UEvent<LeaderboardEventPayload.Update<?, ?>>> UPDATE_LEADERBOARD = Key.of(Atlantis.ID, "event/update_leaderboard");
    public static final Key<UEvent<LeaderboardEventPayload.Recalculate.PreAll<?, ?>>> RECALCULATE_LEADERBOARD_PRE_ALL = Key.of(Atlantis.ID, "event/recalculate_leaderboard/pre_all");
    public static final Key<UEvent<LeaderboardEventPayload.Recalculate.PostAll<?, ?>>> RECALCULATE_LEADERBOARD_POST_ALL = Key.of(Atlantis.ID, "event/recalculate_leaderboard/post_all");
    public static final Key<UEvent<LeaderboardEventPayload.Recalculate.Pre<?, ?>>> RECALCULATE_LEADERBOARD_PRE = Key.of(Atlantis.ID, "event/recalculate_leaderboard/pre");
    public static final Key<UEvent<LeaderboardEventPayload.Recalculate.Post<?, ?>>> RECALCULATE_LEADERBOARD_POST = Key.of(Atlantis.ID, "event/recalculate_leaderboard/post");

    public static final Key<UEvent<PageEventPayload.Construct>> CONSTRUCT_PAGE = Key.of(Atlantis.ID, "event/construct_page");
    public static final Key<UEvent<PageEventPayload.Decorate>> DECORATE_PAGE = Key.of(Atlantis.ID, "event/decorate_page");
    public static final Key<UEvent<PageEventPayload.Destruct>> DESTRUCT_PAGE = Key.of(Atlantis.ID, "event/destruct_page");
    public static final Key<UEvent<PageEventPayload.Press>> PRESS_PAGE = Key.of(Atlantis.ID, "event/press_page");

    public static final Key<UEvent<RegisterModExtensionsEventPayload>> REGISTER_MOD_EXTENSIONS = Key.of(Atlantis.ID, "event/register_mod_extensions");
    public static final Key<UEvent<SetPlaceholderProviderEventPayload>> SET_PLACEHOLDER_PROVIDER = Key.of(Atlantis.ID, "event/set_placeholder_provider");
    public static final Key<UEvent<RegistryInjectEventPayload>> REGISTRY_INJECT = Key.of(Atlantis.ID, "event/registry_inject");

    public static final Key<UEvent<PlayerEventPayload.LogIn>> LOG_IN = Key.of(Atlantis.ID, "event/log_in");
    public static final Key<UEvent<PlayerEventPayload.LogOut>> LOG_OUT = Key.of(Atlantis.ID, "event/log_out");
    public static final Key<UEvent<ChatEventPayload>> CHAT = Key.of(Atlantis.ID, "event/chat");
    public static final Key<UEvent<CommandEventPayload>> COMMAND = Key.of(Atlantis.ID, "event/command");

    /**
     * Fires on the Netty I/O thread of the connection, not on the server thread. See {@link PacketInterceptEventPayload}.
     */
    public static final Key<UEvent<PacketInterceptEventPayload>> INTERCEPT_PACKET = Key.of(Atlantis.ID, "event/intercept_packet");

    public static final Key<UEvent<ServerLifecycleEventPayload.Starting>> SERVER_STARTING = Key.of(Atlantis.ID, "event/server/starting");
    public static final Key<UEvent<ServerLifecycleEventPayload.Started>> SERVER_STARTED = Key.of(Atlantis.ID, "event/server/started");
    public static final Key<UEvent<ServerLifecycleEventPayload.Stopping>> SERVER_STOPPING = Key.of(Atlantis.ID, "event/server/stopping");
    public static final Key<UEvent<ServerLifecycleEventPayload.Stopped>> SERVER_STOPPED = Key.of(Atlantis.ID, "event/server/stopped");
    public static final Key<UEvent<ServerTickEventPayload.Pre>> SERVER_TICK_PRE = Key.of(Atlantis.ID, "event/server_tick/pre");
    public static final Key<UEvent<ServerTickEventPayload.Post>> SERVER_TICK_POST = Key.of(Atlantis.ID, "event/server_tick/post");

    public static final Key<UEvent<CaptureEventPayload.Start>> POKEMON_CAPTURE_START = Key.of(Atlantis.ID, "event/pokemon/capture/start");
    public static final Key<UEvent<CaptureEventPayload.Success>> POKEMON_CAPTURE_SUCCESS = Key.of(Atlantis.ID, "event/pokemon/capture/success");
    public static final Key<UEvent<CaptureEventPayload.Fail>> POKEMON_CAPTURE_FAIL = Key.of(Atlantis.ID, "event/pokemon/capture/fail");
    public static final Key<UEvent<BattleEventPayload.StartPre>> POKEMON_BATTLE_START_PRE = Key.of(Atlantis.ID, "event/pokemon/battle_start/pre");
    public static final Key<UEvent<BattleEventPayload.StartPost>> POKEMON_BATTLE_START_POST = Key.of(Atlantis.ID, "event/pokemon/battle_start/post");
    public static final Key<UEvent<BattleEventPayload.End>> POKEMON_BATTLE_END = Key.of(Atlantis.ID, "event/pokemon/battle_end");
    public static final Key<UEvent<EvolveEventPayload.Pre>> POKEMON_EVOLVE_PRE = Key.of(Atlantis.ID, "event/pokemon/evolve/pre");
    public static final Key<UEvent<EvolveEventPayload.Post>> POKEMON_EVOLVE_POST = Key.of(Atlantis.ID, "event/pokemon/evolve/post");
    public static final Key<UEvent<MegaEvolveEventPayload>> POKEMON_MEGA_EVOLVE = Key.of(Atlantis.ID, "event/pokemon/mega_evolve");
    public static final Key<UEvent<LevelUpEventPayload>> POKEMON_LEVEL_UP = Key.of(Atlantis.ID, "event/pokemon/level_up");
    public static final Key<UEvent<ExperienceGainEventPayload>> POKEMON_EXPERIENCE_GAIN = Key.of(Atlantis.ID, "event/pokemon/experience_gain");
    public static final Key<UEvent<FriendshipEventPayload>> POKEMON_FRIENDSHIP_CHANGE = Key.of(Atlantis.ID, "event/pokemon/friendship_change");
    public static final Key<UEvent<FaintEventPayload>> POKEMON_FAINT = Key.of(Atlantis.ID, "event/pokemon/faint");
    public static final Key<UEvent<EggHatchEventPayload>> POKEMON_EGG_HATCH = Key.of(Atlantis.ID, "event/pokemon/egg_hatch");
    public static final Key<UEvent<SendOutEventPayload.Pre>> POKEMON_SEND_OUT_PRE = Key.of(Atlantis.ID, "event/pokemon/send_out/pre");
    public static final Key<UEvent<SendOutEventPayload.Post>> POKEMON_SEND_OUT_POST = Key.of(Atlantis.ID, "event/pokemon/send_out/post");
    public static final Key<UEvent<RecallEventPayload>> POKEMON_RECALL = Key.of(Atlantis.ID, "event/pokemon/recall");
    public static final Key<UEvent<SpawnEventPayload>> POKEMON_SPAWN = Key.of(Atlantis.ID, "event/pokemon/spawn");
    public static final Key<UEvent<TradeEventPayload.Pre>> POKEMON_TRADE_PRE = Key.of(Atlantis.ID, "event/pokemon/trade/pre");
    public static final Key<UEvent<TradeEventPayload.Post>> POKEMON_TRADE_POST = Key.of(Atlantis.ID, "event/pokemon/trade/post");
    public static final Key<UEvent<StarterChosenEventPayload>> POKEMON_STARTER_CHOSEN = Key.of(Atlantis.ID, "event/pokemon/starter_chosen");
    public static final Key<UEvent<ReceivedEventPayload>> POKEMON_RECEIVED = Key.of(Atlantis.ID, "event/pokemon/received");
    public static final Key<UEvent<ReleaseEventPayload>> POKEMON_RELEASE = Key.of(Atlantis.ID, "event/pokemon/release");
    public static final Key<UEvent<NicknameEventPayload>> POKEMON_NICKNAME = Key.of(Atlantis.ID, "event/pokemon/nickname");
    public static final Key<UEvent<HeldItemEventPayload.Pre>> POKEMON_HELD_ITEM_PRE = Key.of(Atlantis.ID, "event/pokemon/held_item/pre");
    public static final Key<UEvent<HeldItemEventPayload.Post>> POKEMON_HELD_ITEM_POST = Key.of(Atlantis.ID, "event/pokemon/held_item/post");

    private final Key<UEvent<Payload>> eventType;

    /**
     * Creates an event that wraps no object.
     *
     * @param type the type of the wrapper
     * @param eventType the key of the event type
     */
    protected UEvent(ModObjectKey type, Key<UEvent<Payload>> eventType) {
        super(new ModObject(type, null));
        this.eventType = eventType;
    }

    /**
     * Always throws, because an event wraps no object.
     *
     * @return never returns
     * @throws IllegalDereferenceException always
     */
    @Override
    public Payload dereference() {
        throw new IllegalDereferenceException("Event wrappers cannot be dereferenced");
    }

    /**
     * Always throws, because an event wraps no object.
     *
     * @return never returns
     * @throws IllegalDereferenceException always
     */
    @Override
    public CompletableFuture<Payload> future() {
        throw new IllegalDereferenceException("Event wrappers cannot be dereferenced");
    }

    /**
     * @return the key of the event type
     */
    public Key<UEvent<Payload>> eventType() {
        return this.eventType;
    }

    /**
     * Calls the listeners in {@link Priority} order. If the payload is
     * {@link de.waterdu.atlantis.mod.impl.common.event.Cancellable} and becomes canceled, the remaining listeners are not
     * called.
     *
     * @return the same payload, after the listeners changed it
     */
    public abstract Payload emit(Payload payload);

    /**
     * Adds a listener with {@link Priority#NORMAL}.
     *
     * @param handler return {@link InteractionResult#PASS} to continue. Any other result cancels a
     *     {@link de.waterdu.atlantis.mod.impl.common.event.Cancellable} payload.
     */
    public void listen(Function<Payload, InteractionResult> handler) {
        this.listen(Priority.NORMAL, handler);
    }

    /**
     * Listeners with the same priority are called in the order that they were added.
     *
     * @param handler return {@link InteractionResult#PASS} to continue. Any other result cancels a
     *     {@link de.waterdu.atlantis.mod.impl.common.event.Cancellable} payload.
     */
    public abstract void listen(Priority priority, Function<Payload, InteractionResult> handler);

    /**
     * Sets the order in which listeners are called. Listeners with {@link #HIGHEST} are called first.
     */
    public enum Priority {

        HIGHEST,
        HIGH,
        NORMAL,
        LOW,
        LOWEST,
        ;
    }
}
