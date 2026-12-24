package de.waterdu.atlantis.mod.impl.pixelmon.event;

import com.pixelmonmod.pixelmon.Pixelmon;
import com.pixelmonmod.pixelmon.api.battles.BattleEndCause;
import com.pixelmonmod.pixelmon.api.enums.DeleteType;
import com.pixelmonmod.pixelmon.api.enums.ExperienceGainType;
import com.pixelmonmod.pixelmon.api.events.CaptureEvent;
import com.pixelmonmod.pixelmon.api.events.EggHatchEvent;
import com.pixelmonmod.pixelmon.api.events.EvolveEvent;
import com.pixelmonmod.pixelmon.api.events.ExperienceGainEvent;
import com.pixelmonmod.pixelmon.api.events.HeldItemChangedEvent;
import com.pixelmonmod.pixelmon.api.events.LevelUpEvent;
import com.pixelmonmod.pixelmon.api.events.MegaEvolutionEvent;
import com.pixelmonmod.pixelmon.api.events.PixelmonDeletedEvent;
import com.pixelmonmod.pixelmon.api.events.PixelmonFaintEvent;
import com.pixelmonmod.pixelmon.api.events.PixelmonTradeEvent;
import com.pixelmonmod.pixelmon.api.events.PokemonReceivedEvent;
import com.pixelmonmod.pixelmon.api.events.PokemonRetrievedEvent;
import com.pixelmonmod.pixelmon.api.events.PokemonSendOutEvent;
import com.pixelmonmod.pixelmon.api.events.battles.BattleEndEvent;
import com.pixelmonmod.pixelmon.api.events.battles.BattleStartedEvent;
import com.pixelmonmod.pixelmon.api.events.pokemon.FriendshipChangedEvent;
import com.pixelmonmod.pixelmon.api.events.pokemon.SetNicknameEvent;
import com.pixelmonmod.pixelmon.api.events.spawning.SpawnEvent;
import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import com.pixelmonmod.pixelmon.battles.controller.BattleController;
import com.pixelmonmod.pixelmon.battles.controller.participants.PixelmonWrapper;
import com.pixelmonmod.pixelmon.entities.pixelmon.PixelmonEntity;
import de.waterdu.atlantis.mod.Mods;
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
import de.waterdu.atlantis.mod.impl.pixelmon.HeldItemChanges;
import de.waterdu.atlantis.mod.impl.pixelmon.wrapper.pokemon.battle.PixelmonBattle;
import de.waterdu.atlantis.mod.impl.pixelmon.wrapper.pokemon.battle.PixelmonBattleParticipant;
import de.waterdu.atlantis.mod.impl.pixelmon.wrapper.pokemon.battle.PixelmonBattleResult;
import de.waterdu.atlantis.mod.impl.pixelmon.wrapper.pokemon.entity.PixelmonPokemonEntity;
import de.waterdu.atlantis.mod.impl.pixelmon.wrapper.pokemon.pokemon.PixelmonPokemon;
import de.waterdu.atlantis.mod.impl.pixelmon.wrapper.pokemon.pokemon.properties.PixelmonPokeBall;
import de.waterdu.atlantis.mod.impl.pixelmon.wrapper.pokemon.storage.PixelmonSlots;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattleParticipant;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattleResult;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Forwards Pixelmon events to the loader-neutral Pokémon events in {@link UEvent}.
 */
public final class PixelmonEventBridge {

    private PixelmonEventBridge() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Subscribes to the Pixelmon events. Each handler emits the matching {@link UEvent}. For cancelable events, a
     * canceled payload cancels the Pixelmon event. Changed values, such as the new level, go back to the Pixelmon
     * event.
     * <p>
     * After all other listeners, an evolution is canceled if no storage holds the Pokémon, for example because a listener
     * took it out. Pixelmon would else start it without an entity, and the player could not close the evolution screen.
     * This also applies to an event without a player, for which Pixelmon starts no evolution, but leaves an entity that it
     * spawned for it in the world.
     * <p>
     * A mega evolution in a battle fires the event once, for {@code MegaEvolutionEvent.Battle} and after all other listeners.
     * Pixelmon posts {@code MegaEvolutionEvent.Post} up to two more times for it, and also for each other change of the
     * form with an animation, such as a nectar.
     * <p>
     * The faint event does not fire on the client thread. On another thread than the server thread, it fires only for a Pokémon
     * that a party or a PC holds, see {@link #isReal(Pokemon)}. The friendship event fires only for a new value of a Pokémon that
     * a storage holds or that is out, see {@link #exists(Pokemon)}.
     *
     * @param bus the Pixelmon event bus
     */
    public static void register(IEventBus bus) {
        HeldItemChanges.register(bus);
        bus.addListener(CaptureEvent.StartCapture.class, event -> {
            var payload = emit(UEvent.POKEMON_CAPTURE_START, new CaptureEventPayload.Start(
                    event, event.getPlayer(), pokemon(event.getPokemon()), new PixelmonPokeBall(event.getPokeBall()), entity(event.getPokemon())
            ));
            if (payload.cancelled()) {
                event.setCanceled(true);
            }
        });
        bus.addListener(CaptureEvent.SuccessfulCapture.class, event -> emit(UEvent.POKEMON_CAPTURE_SUCCESS, new CaptureEventPayload.Success(
                event, event.getPlayer(), pokemon(event.getPokemon()), new PixelmonPokeBall(event.getPokeBall()), entity(event.getPokemon())
        )));
        bus.addListener(CaptureEvent.FailedCapture.class, event -> emit(UEvent.POKEMON_CAPTURE_FAIL, new CaptureEventPayload.Fail(
                event, event.getPlayer(), pokemon(event.getPokemon()), new PixelmonPokeBall(event.getPokeBall()), entity(event.getPokemon())
        )));

        bus.addListener(BattleStartedEvent.Pre.class, event -> {
            if (emit(UEvent.POKEMON_BATTLE_START_PRE, new BattleEventPayload.StartPre(event, new PixelmonBattle(event.getBattleController()))).cancelled()) {
                event.setCanceled(true);
            }
        });
        bus.addListener(BattleStartedEvent.Post.class, event -> {
            var battle = new PixelmonBattle(event.getBattleController());
            ActiveBattles.started(battle);
            emit(UEvent.POKEMON_BATTLE_START_POST, new BattleEventPayload.StartPost(event, battle));
        });
        bus.addListener(BattleEndEvent.class, event -> {
            keepExperience(event.getBattleController());
            var results = new LinkedHashMap<UBattleParticipant<?>, UBattleResult<?>>();
            event.getResults().forEach((participant, result) -> results.put(new PixelmonBattleParticipant(participant), new PixelmonBattleResult(result)));
            var battle = new PixelmonBattle(event.getBattleController());
            ActiveBattles.ended(battle);
            var reason = reason(event.getCause());
            var ending = BattleEnds.ending(battle, reason, cause(reason, results));
            emit(UEvent.POKEMON_BATTLE_END, new BattleEventPayload.End(event, battle, results, ending.reason(), ending.cause()));
        });

        bus.addListener(EvolveEvent.Pre.class, event -> {
            if (emit(UEvent.POKEMON_EVOLVE_PRE, new EvolveEventPayload.Pre(event, event.getPlayer(), pokemon(event.getPokemon()))).cancelled()) {
                event.setCanceled(true);
            }
        });
        bus.addListener(EventPriority.LOWEST, false, EvolveEvent.Pre.class, event -> {
            if (!PixelmonSlots.isHeld(event.getPokemon())) {
                event.setCanceled(true);
            }
        });
        bus.addListener(EvolveEvent.Post.class, event -> emit(UEvent.POKEMON_EVOLVE_POST, new EvolveEventPayload.Post(event, event.getPlayer(), pokemon(event.getPokemon()))));
        bus.addListener(EventPriority.LOWEST, false, MegaEvolutionEvent.Battle.class, event -> {
            var wrapper = event.getPixelmonWrapper();
            emit(UEvent.POKEMON_MEGA_EVOLVE, new MegaEvolveEventPayload(event, event.getPlayer(), pokemon(wrapper), wrapper.bc == null ? null : new PixelmonBattle(wrapper.bc)));
        });
        bus.addListener(MegaEvolutionEvent.Post.class, event -> {
            if (!(event.getPokemon() instanceof PixelmonWrapper) && event.getPokemon().getForm().isMegaForm()) {
                emit(UEvent.POKEMON_MEGA_EVOLVE, new MegaEvolveEventPayload(event, event.getPlayer(), pokemon(event.getPokemon()), null));
            }
        });

        bus.addListener(LevelUpEvent.Pre.class, event -> {
            var payload = emit(UEvent.POKEMON_LEVEL_UP, new LevelUpEventPayload(event, event.getPlayer(), pokemon(event.getPokemon()), event.getBeforeLevel(), event.getAfterLevel()));
            if (payload.cancelled()) {
                event.setCanceled(true);
            } else {
                event.setAfterLevel(payload.newLevel());
            }
        });
        bus.addListener(ExperienceGainEvent.class, event -> {
            if (BattleCopies.isTransferring()) {
                return;
            }

            var payload = emit(UEvent.POKEMON_EXPERIENCE_GAIN, new ExperienceGainEventPayload(
                    event, event.pokemon.getOwnerPlayer(), pokemon(event.pokemon), event.getExperience(), event.isFromBattle()
            ));
            if (payload.cancelled()) {
                event.setCanceled(true);
            } else {
                event.setExperience(payload.experience());
            }
        });
        bus.addListener(FriendshipChangedEvent.class, event -> {
            if (event.getPreviousFriendshipAmount() != event.getActualNextFriendshipAmount() && PixelmonEventBridge.exists(event.getPokemon())) {
                emit(UEvent.POKEMON_FRIENDSHIP_CHANGE, new FriendshipEventPayload(
                        event, event.getPokemon().getOwnerPlayer(), pokemon(event.getPokemon()), event.getPreviousFriendshipAmount(), event.getActualNextFriendshipAmount()
                ));
            }
        });
        bus.addListener(PixelmonFaintEvent.Post.class, event -> {
            if (PixelmonEventBridge.isReal(event.getPokemon())) {
                emit(UEvent.POKEMON_FAINT, new FaintEventPayload(event, event.getPlayer(), pokemon(event.getPokemon())));
            }
        });
        bus.addListener(EggHatchEvent.Post.class, event -> emit(UEvent.POKEMON_EGG_HATCH, new EggHatchEventPayload(event, event.getPlayer(), pokemon(event.getPokemon()))));

        bus.addListener(PokemonSendOutEvent.Pre.class, event -> {
            if (emit(UEvent.POKEMON_SEND_OUT_PRE, new SendOutEventPayload.Pre(event, event.getPlayer(), pokemon(event.getPokemon()))).cancelled()) {
                event.setCanceled(true);
            }
        });
        bus.addListener(PokemonSendOutEvent.Post.class, event -> emit(UEvent.POKEMON_SEND_OUT_POST, new SendOutEventPayload.Post(
                event, event.getPlayer(), pokemon(event.getPokemon()), new PixelmonPokemonEntity(event.getEntity())
        )));
        bus.addListener(PokemonRetrievedEvent.Post.class, event -> emit(UEvent.POKEMON_RECALL, new RecallEventPayload(
                event, event.getOwner() instanceof ServerPlayer player ? player : null, pokemon(event.getPokemon())
        )));
        bus.addListener(SpawnEvent.class, event -> {
            if (event.action.getOrCreateEntity() instanceof PixelmonEntity entity
                    && emit(UEvent.POKEMON_SPAWN, new SpawnEventPayload(event, new PixelmonPokemonEntity(entity))).cancelled()) {
                event.setCanceled(true);
            }
        });

        bus.addListener(PixelmonTradeEvent.Pre.class, event -> {
            var payload = emit(UEvent.POKEMON_TRADE_PRE, new TradeEventPayload.Pre(
                    event,
                    event.getPlayer1() instanceof ServerPlayer player1 ? player1 : null, pokemon(event.getPokemon1()),
                    event.getPlayer2() instanceof ServerPlayer player2 ? player2 : null, pokemon(event.getPokemon2())
            ));
            if (payload.cancelled()) {
                event.setCanceled(true);
            }
        });
        bus.addListener(PixelmonTradeEvent.Post.class, event -> emit(UEvent.POKEMON_TRADE_POST, new TradeEventPayload.Post(
                event,
                event.getPlayer1() instanceof ServerPlayer player1 ? player1 : null, pokemon(event.getPokemon1()),
                event.getPlayer2() instanceof ServerPlayer player2 ? player2 : null, pokemon(event.getPokemon2())
        )));

        bus.addListener(PokemonReceivedEvent.class, event -> {
            if (PokemonReceivedEvent.Constants.STARTER.equals(event.getCause())
                    && emit(UEvent.POKEMON_STARTER_CHOSEN, new StarterChosenEventPayload(event, event.getPlayer(), pokemon(event.getPokemon()))).cancelled()) {
                event.setCanceled(true);
                Mods.pokemon().setChosenStarter(PlayerReference.get(event.getPlayer()), false);
                return;
            }

            if (PokemonReceivedEvent.Constants.EVOLUTION.equals(event.getCause())) {
                return;
            }

            emit(UEvent.POKEMON_RECEIVED, new ReceivedEventPayload(event, event.getPlayer().getUUID(), event.getPlayer(), pokemon(event.getPokemon()), event.getCause()));
        });
        bus.addListener(PixelmonDeletedEvent.class, event -> {
            if (event.deleteType == DeleteType.PC) {
                emit(UEvent.POKEMON_RELEASE, new ReleaseEventPayload(event, event.player, pokemon(event.pokemon)));
            }
        });
        bus.addListener(SetNicknameEvent.class, event -> {
            var payload = emit(UEvent.POKEMON_NICKNAME, new NicknameEventPayload(event, event.player, pokemon(event.pokemon), event.nickname));
            if (payload.cancelled()) {
                event.setCanceled(true);
            } else {
                event.nickname = payload.nickname() == null ? "" : payload.nickname();
            }
        });
        bus.addListener(HeldItemChangedEvent.Pre.class, event -> {
            if (HeldItemChanges.isRestoring()) {
                return;
            }

            var payload = emit(UEvent.POKEMON_HELD_ITEM_PRE, new HeldItemEventPayload.Pre(event, event.getPlayer(), pokemon(event.getPokemon()), event.getHeldItem()));
            if (payload.cancelled()) {
                event.setCanceled(true);
            } else {
                event.setHeldItem(payload.item() == event.getHeldItem() ? payload.item() : payload.item().copyWithCount(1));
            }
        });
        bus.addListener(HeldItemChangedEvent.Post.class, event -> {
            if (HeldItemChanges.isRestoring()) {
                return;
            }

            var payload = new HeldItemEventPayload.Post(event, event.getPlayer(), pokemon(event.getPokemon()), event.getHeldItem());
            if (!HeldItemChanges.holdPost(event.getPokemon(), () -> emit(UEvent.POKEMON_HELD_ITEM_POST, payload))) {
                emit(UEvent.POKEMON_HELD_ITEM_POST, payload);
            }
        });
    }

    /**
     * Checks if a faint of a Pokémon is one for listeners, which expect the server thread. Pixelmon posts its events also in two
     * other cases. The Pokémon editor screen changes copies on the client thread, and
     * the server fires the events when it applies the changes. The world generation makes wild Pokémon for new structures on
     * its own threads, and sets their values before they are in the world. A Pokémon in a party or a PC counts on each thread of
     * the server, so that a change by an addon on another thread is not lost.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if the event must fire
     */
    private static boolean isReal(Pokemon pokemon) {
        if (ClientThread.isCurrent()) {
            return false;
        }

        var server = ServerUtils.server();
        return server != null && server.isSameThread() || PixelmonSlots.isHeld(pokemon);
    }

    /**
     * Checks if a storage holds the Pokémon, or if it is out. Pixelmon also sets the friendship of a Pokémon that it only makes,
     * reads or copies, before it is in a storage or in the world. Checked in Pixelmon 9.4.2: a battle changes its own copy, a
     * {@link PixelmonWrapper}, and writes the value to the Pokémon itself at the end of each turn and of the battle, so the event
     * fires then and not for the copy. An entity counts only on the server thread, and only if it has this object, because a copy
     * has the same UUID. An entity that a battle sent out has the copy of the battle.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if it is held, or has an entity on the server side
     */
    private static boolean exists(Pokemon pokemon) {
        if (ClientThread.isCurrent() || pokemon instanceof PixelmonWrapper) {
            return false;
        }

        if (PixelmonSlots.isHeld(pokemon)) {
            return true;
        }

        var server = ServerUtils.server();
        if (server == null || !server.isSameThread()) {
            return false;
        }

        for (var level : server.getAllLevels()) {
            if (level.getEntity(pokemon.getUUID()) instanceof PixelmonEntity entity) {
                var shown = entity.getPokemon();
                return shown == pokemon || shown instanceof PixelmonWrapper wrapper && wrapper.getOriginalPokemon() == pokemon;
            }
        }

        return false;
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
     * Gets the reason for a Pixelmon end cause. Checked in the bytecode of Pixelmon 9.4.2:
     * <ul>
     *     <li>{@code PixelmonPlayerTracker} ends the battle of a player with {@code player_quit} at logout and
     *     {@code entity_death} at death.</li>
     *     <li>{@code StandardBattleController} uses {@code normal}, {@code flee}, {@code forfeit},
     *     {@code entity_death} and {@code battle_error}.</li>
     *     <li>{@code EndBattleCommand} ({@code /endbattle [player]}) ends with {@code command}, and
     *     {@code BattleController.endBattleWithoutXP()} with {@code force}. Both are {@link BattleEndReason#COMMAND}.
     *     The command source is the cause (see {@link BattleEnds#commandSource()}).</li>
     *     <li>The other abnormal causes ({@code entity_despawn}, {@code player_login}, {@code player_editing_party},
     *     {@code too_far_from_battle}) and the abnormal causes of other mods are {@link BattleEndReason#OTHER}. A
     *     cause that Pixelmon does not know and that is not abnormal is {@link BattleEndReason#NORMAL}.</li>
     * </ul>
     *
     * @param cause the end cause of Pixelmon
     * @return the reason
     */
    private static BattleEndReason reason(BattleEndCause cause) {
        if (!cause.id().getNamespace().equals(Pixelmon.MODID)) {
            return cause.abnormal() ? BattleEndReason.OTHER : BattleEndReason.NORMAL;
        }

        return switch (cause.id().getPath()) {
            case "normal" -> BattleEndReason.NORMAL;
            case "poke_ball_capture" -> BattleEndReason.CAPTURE;
            case "forfeit" -> BattleEndReason.FORFEIT;
            case "flee" -> BattleEndReason.FLEE;
            case "entity_death" -> BattleEndReason.DEATH;
            case "player_quit" -> BattleEndReason.DISCONNECT;
            case "battle_error" -> BattleEndReason.ERROR;
            case "command", "force" -> BattleEndReason.COMMAND;
            case "entity_despawn", "player_login", "player_editing_party", "too_far_from_battle" -> BattleEndReason.OTHER;
            default -> cause.abnormal() ? BattleEndReason.OTHER : BattleEndReason.NORMAL;
        };
    }

    /**
     * Gets the participant that Pixelmon makes the cause of the end, where the event tells it. A forfeit gives a
     * defeat to the side that forfeits, so the cause is a player of that side, or else its first participant. A
     * flight gives a flight to every participant, so the cause is known only when one participant is a player.
     *
     * @param reason the reason that Pixelmon tells
     * @param results the result of each participant
     * @return the UUID of the cause, or {@code null}
     */
    private static @Nullable UUID cause(BattleEndReason reason, Map<UBattleParticipant<?>, UBattleResult<?>> results) {
        if (reason == BattleEndReason.FORFEIT) {
            UUID loser = null;
            for (var entry : results.entrySet()) {
                if (entry.getValue().isDefeat()) {
                    if (entry.getKey().isPlayer()) {
                        return entry.getKey().uuid();
                    }

                    loser = loser == null ? entry.getKey().uuid() : loser;
                }
            }
            return loser;
        }

        if (reason == BattleEndReason.FLEE) {
            var players = results.keySet().stream().filter(UBattleParticipant::isPlayer).toList();
            return players.size() == 1 ? players.getFirst().uuid() : null;
        }

        return null;
    }

    /**
     * Gives each real Pokémon of a side that keeps its experience the experience that its copy earned. Pixelmon writes
     * the level and the experience of a battle Pokémon back to the copy only after {@link BattleEndEvent}, so the copy
     * still has its experience from the start, and the battle Pokémon has the experience now. A battle Pokémon with a
     * temporary level (a level cap) earned no experience that Pixelmon keeps, so it gives none.
     *
     * @param battle the battle that ends
     */
    private static void keepExperience(BattleController battle) {
        for (var participant : battle.participants()) {
            if (participant.allPokemon == null) {
                continue;
            }

            for (var wrapper : participant.allPokemon) {
                var copy = BattleCopies.take(wrapper.getOriginalPokemon());
                if (copy == null || wrapper.hasTempLevel()) {
                    continue;
                }

                var gained = copy.gained(new PixelmonPokemon(wrapper).experience());
                if (gained > 0) {
                    BattleCopies.transfer(() -> PixelmonPokemon.unwrap(copy.original()).getPokemonLevelContainer().awardEXP(gained, ExperienceGainType.BATTLE));
                }
            }
        }
    }

    /**
     * Wraps the Pixelmon Pokémon.
     *
     * @param pokemon the Pokémon
     * @return the wrapped Pokémon
     */
    private static PixelmonPokemon pokemon(Pokemon pokemon) {
        return new PixelmonPokemon(pokemon);
    }

    /**
     * Gets the entity of the Pokémon.
     *
     * @param pokemon the Pokémon
     * @return the wrapped entity, or {@code null} if the Pokémon has no entity
     */
    private static @Nullable PixelmonPokemonEntity entity(Pokemon pokemon) {
        return pokemon.getPixelmonEntity().map(PixelmonPokemonEntity::new).orElse(null);
    }
}
