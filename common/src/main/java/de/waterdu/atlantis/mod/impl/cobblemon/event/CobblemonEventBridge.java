package de.waterdu.atlantis.mod.impl.cobblemon.event;

import com.cobblemon.mod.common.api.Priority;
import com.cobblemon.mod.common.api.battles.model.BattleEndResult;
import com.cobblemon.mod.common.api.battles.model.PokemonBattle;
import com.cobblemon.mod.common.api.battles.model.actor.ActorType;
import com.cobblemon.mod.common.api.battles.model.actor.BattleActor;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.api.events.pokemon.HeldItemEvent;
import com.cobblemon.mod.common.api.pokemon.experience.BattleExperienceSource;
import com.cobblemon.mod.common.api.reactive.Observable;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.pokemon.activestate.ActivePokemonState;
import com.cobblemon.mod.common.trade.PlayerTradeParticipant;
import com.cobblemon.mod.common.trade.TradeParticipant;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import com.google.common.collect.MapMaker;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.cobblemon.CobblemonProxy;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.battle.CobblemonBattle;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.battle.CobblemonBattleParticipant;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.battle.CobblemonBattleResult;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.entity.CobblemonPokemonEntity;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.CobblemonPokemon;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.CobblemonPokeBall;
import de.waterdu.atlantis.mod.impl.common.battle.ActiveBattles;
import de.waterdu.atlantis.mod.impl.common.battle.BattleCopies;
import de.waterdu.atlantis.mod.impl.common.battle.BattleEnds;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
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
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattleParticipant;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattleResult;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Forwards Cobblemon events to the loader-neutral Pokémon events in {@link UEvent}.
 */
public final class CobblemonEventBridge {

    private static final Map<UUID, UUID> OWNERS = new ConcurrentHashMap<>();
    private static final Map<Pokemon, Integer> LEVEL_UP_EXPERIENCE = new MapMaker().weakKeys().makeMap();
    private static final Map<Pokemon, Boolean> RECALLED = new MapMaker().weakKeys().makeMap();

    private CobblemonEventBridge() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Subscribes to the Cobblemon events. Each handler emits the matching {@link UEvent}. For cancelable events, a
     * canceled payload cancels the Cobblemon event. Changed values, such as the new level, go back to the Cobblemon
     * event. {@link UEvent#POKEMON_RECEIVED} fires only when a Pokémon gets a new owner, not when Cobblemon moves it
     * between the party and the PC; the owners of the Pokémon of online players are known from their login.
     * {@link CobblemonCaptures} fires the event for a failed capture, and {@link CobblemonHeldItems} applies the result of the
     * held item event. That event reaches the Atlantis listeners after all others, and not if another mod canceled it.
     */
    public static void register() {
        CobblemonCaptures.register();
        on(CobblemonEvents.THROWN_POKEBALL_HIT, event -> {
            if (event.getPokeBall().getOwner() instanceof ServerPlayer player) {
                var entity = new CobblemonPokemonEntity(event.getPokemon());
                var payload = emit(UEvent.POKEMON_CAPTURE_START, new CaptureEventPayload.Start(event, player, entity.pokemon(), new CobblemonPokeBall(event.getPokeBall().getPokeBall()), entity));
                if (payload.cancelled()) {
                    event.cancel();
                } else {
                    CobblemonCaptures.follow(event, player, event.getPokeBall(), event.getPokemon());
                }
            }
        });
        on(CobblemonEvents.POKEMON_CAPTURED, event -> emit(UEvent.POKEMON_CAPTURE_SUCCESS, new CaptureEventPayload.Success(
                event, event.getPlayer(), pokemon(event.getPokemon()), new CobblemonPokeBall(event.getPokeBallEntity().getPokeBall()), null
        )));

        on(CobblemonEvents.BATTLE_STARTED_PRE, event -> {
            if (emit(UEvent.POKEMON_BATTLE_START_PRE, new BattleEventPayload.StartPre(event, new CobblemonBattle(event.getBattle()))).cancelled()) {
                event.cancel();
            }
        });
        on(CobblemonEvents.BATTLE_STARTED_POST, event -> {
            var battle = new CobblemonBattle(event.getBattle());
            ActiveBattles.started(battle);
            emit(UEvent.POKEMON_BATTLE_START_POST, new BattleEventPayload.StartPost(event, battle));
        });
        on(CobblemonEvents.BATTLE_ENDED, event -> {
            var battle = event.getBattle();
            keepExperience(battle);
            var wrapper = new CobblemonBattle(battle);
            ActiveBattles.ended(wrapper);
            var reason = switch (event.getResult()) {
                case VICTORY -> BattleEndReason.NORMAL;
                case CAPTURE -> BattleEndReason.CAPTURE;
                case FORFEIT -> BattleEndReason.FORFEIT;
                case FLED -> BattleEndReason.FLEE;
                case STOPPED -> BattleEndReason.COMMAND;
            };
            var ending = BattleEnds.ending(wrapper, reason, cause(event.getResult(), event.getForfeitedBy(), battle));
            emit(UEvent.POKEMON_BATTLE_END, new BattleEventPayload.End(event, wrapper, results(battle, actor -> {
                if (battle.getWinners().contains(actor)) {
                    return CobblemonBattleResult.VICTORY_RESULT;
                }

                if (battle.getLosers().contains(actor)) {
                    return CobblemonBattleResult.DEFEAT_RESULT;
                }

                return event.getResult() == BattleEndResult.FLED && actor.getType() == ActorType.PLAYER ? CobblemonBattleResult.FLEE_RESULT : CobblemonBattleResult.DRAW_RESULT;
            }), ending.reason(), ending.cause()));
        });

        on(CobblemonEvents.EVOLUTION_ACCEPTED, event -> {
            if (emit(UEvent.POKEMON_EVOLVE_PRE, new EvolveEventPayload.Pre(event, event.getPokemon().getOwnerPlayer(), pokemon(event.getPokemon()))).cancelled()) {
                event.cancel();
            }
        });
        on(CobblemonEvents.EVOLUTION_COMPLETE, event -> emit(UEvent.POKEMON_EVOLVE_POST, new EvolveEventPayload.Post(event, event.getPokemon().getOwnerPlayer(), pokemon(event.getPokemon()))));
        on(CobblemonEvents.MEGA_EVOLUTION, event -> {
            var pokemon = event.getPokemon().getOriginalPokemon();
            emit(UEvent.POKEMON_MEGA_EVOLVE, new MegaEvolveEventPayload(event, pokemon.getOwnerPlayer(), pokemon(pokemon), new CobblemonBattle(event.getBattle())));
        });

        on(CobblemonEvents.LEVEL_UP_EVENT, event -> {
            var payload = emit(UEvent.POKEMON_LEVEL_UP, new LevelUpEventPayload(event, event.getPokemon().getOwnerPlayer(), pokemon(event.getPokemon()), event.getOldLevel(), event.getNewLevel()));
            event.setNewLevel(payload.newLevel());
            LEVEL_UP_EXPERIENCE.put(event.getPokemon(), event.getPokemon().getExperience());
        });
        on(CobblemonEvents.EXPERIENCE_GAINED_EVENT_POST, event -> keepLevelUpExperience(event.getPokemon()));
        on(CobblemonEvents.EXPERIENCE_GAINED_EVENT_PRE, event -> {
            if (event.getSource() instanceof BattleExperienceSource source && !CobblemonProxy.givesExperience(source.getBattle())) {
                event.cancel();
                return;
            }

            if (BattleCopies.isTransferring()) {
                return;
            }

            var payload = emit(UEvent.POKEMON_EXPERIENCE_GAIN, new ExperienceGainEventPayload(
                    event, event.getPokemon().getOwnerPlayer(), pokemon(event.getPokemon()), event.getExperience(), event.getSource() instanceof BattleExperienceSource
            ));
            if (payload.cancelled()) {
                event.cancel();
            } else {
                event.setExperience(payload.experience());
            }
        });
        on(CobblemonEvents.FRIENDSHIP_UPDATED, event -> {
            if (exists(event.getPokemon()) && event.getPokemon().getFriendship() != event.getNewFriendship()) {
                emit(UEvent.POKEMON_FRIENDSHIP_CHANGE, new FriendshipEventPayload(
                        event, event.getPokemon().getOwnerPlayer(), pokemon(event.getPokemon()), event.getPokemon().getFriendship(), event.getNewFriendship()
                ));
            }
        });
        on(CobblemonEvents.POKEMON_FAINTED, event -> {
            if (exists(event.getPokemon())) {
                emit(UEvent.POKEMON_FAINT, new FaintEventPayload(event, event.getPokemon().getOwnerPlayer(), pokemon(event.getPokemon())));
            }
        });
        on(CobblemonEvents.HATCH_EGG_POST, event -> emit(UEvent.POKEMON_EGG_HATCH, new EggHatchEventPayload(event, event.getPlayer(), pokemon(event.getPokemon()))));

        on(CobblemonEvents.POKEMON_SENT_PRE, event -> {
            if (emit(UEvent.POKEMON_SEND_OUT_PRE, new SendOutEventPayload.Pre(event, event.getPokemon().getOwnerPlayer(), pokemon(event.getPokemon()))).cancelled()) {
                event.cancel();
            }
        });
        on(CobblemonEvents.POKEMON_SENT_POST, event -> emit(UEvent.POKEMON_SEND_OUT_POST, new SendOutEventPayload.Post(
                event, event.getPokemon().getOwnerPlayer(), pokemon(event.getPokemon()), new CobblemonPokemonEntity(event.getPokemonEntity())
        )));
        on(CobblemonEvents.POKEMON_RECALL_PRE, event -> RECALLED.put(event.getPokemon(), event.getPokemon().getState() instanceof ActivePokemonState));
        on(CobblemonEvents.POKEMON_RECALL_POST, event -> {
            if (Boolean.TRUE.equals(RECALLED.remove(event.getPokemon()))) {
                emit(UEvent.POKEMON_RECALL, new RecallEventPayload(event, event.getPokemon().getOwnerPlayer(), pokemon(event.getPokemon())));
            }
        });
        on(CobblemonEvents.ENTITY_SPAWN, event -> {
            if (event.getEntity() instanceof PokemonEntity entity && emit(UEvent.POKEMON_SPAWN, new SpawnEventPayload(event, new CobblemonPokemonEntity(entity))).cancelled()) {
                event.cancel();
            }
        });

        on(CobblemonEvents.TRADE_EVENT_PRE, event -> {
            var payload = emit(UEvent.POKEMON_TRADE_PRE, new TradeEventPayload.Pre(
                    event,
                    player(event.getTradeParticipant1()), pokemon(event.getTradeParticipant2Pokemon()),
                    player(event.getTradeParticipant2()), pokemon(event.getTradeParticipant1Pokemon())
            ));
            if (payload.cancelled()) {
                event.cancel();
            }
        });
        on(CobblemonEvents.TRADE_EVENT_POST, event -> emit(UEvent.POKEMON_TRADE_POST, new TradeEventPayload.Post(
                event,
                player(event.getTradeParticipant1()), pokemon(event.getTradeParticipant2Pokemon()),
                player(event.getTradeParticipant2()), pokemon(event.getTradeParticipant1Pokemon())
        )));

        on(CobblemonEvents.STARTER_CHOSEN, event -> {
            if (emit(UEvent.POKEMON_STARTER_CHOSEN, new StarterChosenEventPayload(event, event.getPlayer(), pokemon(event.getPokemon()))).cancelled()) {
                event.cancel();
            }
        });
        on(CobblemonEvents.POKEMON_GAINED, event -> {
            if (event.getPlayerId().equals(OWNERS.put(event.getPokemon().getUuid(), event.getPlayerId()))) {
                return;
            }

            var server = ServerUtils.server();
            var player = server == null ? null : server.getPlayerList().getPlayer(event.getPlayerId());
            emit(UEvent.POKEMON_RECEIVED, new ReceivedEventPayload(event, event.getPlayerId(), player, pokemon(event.getPokemon()), ReceivedEventPayload.UNKNOWN_CAUSE));
        });

        Mods.modLoader().event(UEvent.LOG_IN).listen(payload -> {
            if (payload.player() instanceof ServerPlayer player) {
                for (var owned : PlayerExtensionsKt.party(player)) {
                    OWNERS.put(owned.getUuid(), player.getUUID());
                }

                for (var owned : PlayerExtensionsKt.pc(player)) {
                    OWNERS.put(owned.getUuid(), player.getUUID());
                }
            }
            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.LOG_OUT).listen(payload -> {
            var uuid = payload.player().getUUID();
            OWNERS.values().removeIf(uuid::equals);
            return InteractionResult.PASS;
        });

        on(CobblemonEvents.POKEMON_RELEASED_EVENT_POST, event -> emit(UEvent.POKEMON_RELEASE, new ReleaseEventPayload(event, event.getPlayer(), pokemon(event.getPokemon()))));
        on(CobblemonEvents.POKEMON_NICKNAMED, event -> {
            var nickname = event.getNickname();
            var payload = emit(UEvent.POKEMON_NICKNAME, new NicknameEventPayload(event, event.getPlayer(), pokemon(event.getPokemon()), nickname == null ? null : nickname.getString()));
            if (payload.cancelled()) {
                event.cancel();
            } else {
                var changed = payload.nickname();
                event.setNickname(changed == null || changed.isEmpty() ? null : Component.literal(changed));
            }
        });
        CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.HIGHEST, (Consumer<HeldItemEvent.Pre>) CobblemonHeldItems::begin);
        CobblemonEvents.COSMETIC_ITEM_PRE.subscribe(Priority.HIGHEST, (Consumer<HeldItemEvent.Pre>) CobblemonHeldItems::track);
        CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.LOWEST, (Consumer<HeldItemEvent.Pre>) event -> {
            if (event.isCanceled()) {
                return;
            }

            var payload = emit(UEvent.POKEMON_HELD_ITEM_PRE, new HeldItemEventPayload.Pre(event, event.getPokemon().getOwnerPlayer(), pokemon(event.getPokemon()), event.getReceiving()));
            CobblemonHeldItems.end(event, payload.cancelled(), payload.item());
        });
        CobblemonEvents.HELD_ITEM_POST.subscribe(Priority.LOWEST, (Consumer<HeldItemEvent.Post>) event -> {
            if (CobblemonHeldItems.isChanged(event)) {
                emit(UEvent.POKEMON_HELD_ITEM_POST, new HeldItemEventPayload.Post(event, event.getPokemon().getOwnerPlayer(), pokemon(event.getPokemon()), event.getReceived()));
                CobblemonHeldItems.finish(event);
            }
        });
    }

    /**
     * Checks if a Pokémon is in a store or in the world of the server. Cobblemon also posts events for a Pokémon that it
     * only reads or copies, while it sets its values, and for the copies of the client, when the server sends new values.
     * Checked in Cobblemon 1.8.3: the party and the PC of the client are no stores.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if the Pokémon is in a store or has an entity on the server side
     */
    private static boolean exists(Pokemon pokemon) {
        if (pokemon.getStoreCoordinates().get() != null) {
            return true;
        }

        var entity = pokemon.getEntity();
        return entity != null && !entity.level().isClientSide();
    }

    /**
     * Gives a Pokémon its experience back when a listener kept its level below the one that the experience gives. Cobblemon
     * then sets the experience to the start of the level. The Pokémon keeps at most one point less than the next level
     * needs, because more would change the level.
     *
     * @param pokemon the Pokémon that gained experience
     */
    private static void keepLevelUpExperience(Pokemon pokemon) {
        var experience = LEVEL_UP_EXPERIENCE.remove(pokemon);
        var group = pokemon.getExperienceGroup();
        if (experience != null && pokemon.getLevel() < group.getLevel(experience) && pokemon.canLevelUpFurther()) {
            pokemon.setExperienceAndUpdateLevel(Math.min(experience, group.getExperience(pokemon.getLevel() + 1) - 1));
        }
    }

    /**
     * Subscribes the handler to the Cobblemon event with normal priority.
     *
     * @param observable the Cobblemon event
     * @param handler the handler
     * @param <T> the type of the Cobblemon event
     */
    private static <T> void on(Observable<T> observable, Consumer<T> handler) {
        observable.subscribe(Priority.NORMAL, handler);
    }

    /**
     * Emits the loader-neutral event.
     *
     * @param key the key of the event
     * @param payload the payload to emit
     * @param <P> the type of the payload
     * @return the payload after all listeners ran
     */
    private static <P extends EventPayload> P emit(Key<UEvent<P>> key, P payload) {
        return Mods.modLoader().event(key).emit(payload);
    }

    /**
     * Gets the actor that Cobblemon makes the cause of the end, where the event tells it. Checked in Cobblemon 1.8.3:
     * {@code PokemonBattle.end()} gives {@code forfeitedBy} only for {@code FORFEIT}. A flight is known only when one
     * actor is a player. {@code STOPPED} names nobody: Cobblemon stops the battle when a player leaves or dies, and
     * {@link BattleEnds} finds that player. {@code StopBattleCommand} ({@code /stopbattle <player>}) also stops it, in
     * the call of the command, and {@link BattleEnds} names the source of the command.
     *
     * @param result the end result of Cobblemon
     * @param forfeitedBy the actor that forfeited, or {@code null}
     * @param battle the battle
     * @return the UUID of the cause, or {@code null}
     */
    private static @Nullable UUID cause(BattleEndResult result, @Nullable BattleActor forfeitedBy, PokemonBattle battle) {
        if (result == BattleEndResult.FORFEIT && forfeitedBy != null) {
            return new CobblemonBattleParticipant(forfeitedBy).uuid();
        }

        if (result == BattleEndResult.FLED) {
            UUID player = null;
            for (var actor : battle.getActors()) {
                if (actor.getType() == ActorType.PLAYER) {
                    if (player != null) {
                        return null;
                    }

                    player = new CobblemonBattleParticipant(actor).uuid();
                }
            }
            return player;
        }

        return null;
    }

    /**
     * Gives each real Pokémon of a side that keeps its experience the experience that its copy earned. Cobblemon gives
     * the experience of the battle in {@code PokemonBattle.end()}, before {@code BATTLE_ENDED}, so the copy has it now.
     *
     * @param battle the battle that ends
     */
    private static void keepExperience(PokemonBattle battle) {
        for (var actor : battle.getActors()) {
            for (var battlePokemon : actor.getPokemonList()) {
                var copy = BattleCopies.take(battlePokemon.getOriginalPokemon());
                if (copy == null) {
                    continue;
                }

                var gained = copy.gained(pokemon(battlePokemon.getOriginalPokemon()).experience());
                if (gained > 0) {
                    var source = new BattleExperienceSource(battle, List.of());
                    BattleCopies.transfer(() -> CobblemonPokemon.unwrap(copy.original()).addExperience(source, gained));
                }
            }
        }
    }

    /**
     * Wraps a Cobblemon Pokémon.
     *
     * @param pokemon the Cobblemon Pokémon
     * @return the wrapped Pokémon
     */
    private static CobblemonPokemon pokemon(Pokemon pokemon) {
        return new CobblemonPokemon(pokemon);
    }

    /**
     * Gets the player of a trade participant.
     *
     * @param participant the trade participant
     * @return the player, or {@code null} if the participant is not a player
     */
    private static @Nullable ServerPlayer player(TradeParticipant participant) {
        return participant instanceof PlayerTradeParticipant player ? player.getPlayer() : null;
    }

    /**
     * Gets the result of each actor in the battle, in actor order.
     *
     * @param battle the battle
     * @param result gets the result of an actor
     * @return the result of each actor, keyed by the wrapped actor
     */
    private static Map<UBattleParticipant<?>, UBattleResult<?>> results(PokemonBattle battle, Function<BattleActor, UBattleResult<?>> result) {
        var results = new LinkedHashMap<UBattleParticipant<?>, UBattleResult<?>>();
        for (var actor : battle.getActors()) {
            results.put(new CobblemonBattleParticipant(actor), result.apply(actor));
        }
        return results;
    }
}
