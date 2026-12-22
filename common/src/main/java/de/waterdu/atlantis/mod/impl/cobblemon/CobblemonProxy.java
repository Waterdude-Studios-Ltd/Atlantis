package de.waterdu.atlantis.mod.impl.cobblemon;

import com.cobblemon.mod.common.Cobblemon;
import com.cobblemon.mod.common.CobblemonNetwork;
import com.cobblemon.mod.common.api.abilities.Abilities;
import com.cobblemon.mod.common.api.abilities.AbilityTemplate;
import com.cobblemon.mod.common.api.battles.model.PokemonBattle;
import com.cobblemon.mod.common.api.moves.MoveTemplate;
import com.cobblemon.mod.common.api.moves.Moves;
import com.cobblemon.mod.common.api.moves.categories.DamageCategories;
import com.cobblemon.mod.common.api.npc.NPCClasses;
import com.cobblemon.mod.common.api.npc.configuration.interaction.NoneNPCInteractionConfiguration;
import com.cobblemon.mod.common.api.pokeball.PokeBalls;
import com.cobblemon.mod.common.api.pokemon.Natures;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.api.pokemon.PokemonSpecies;
import com.cobblemon.mod.common.api.storage.PokemonStoreManager;
import com.cobblemon.mod.common.api.storage.party.NPCPartyStore;
import com.cobblemon.mod.common.api.storage.party.PartyStore;
import com.cobblemon.mod.common.api.storage.player.PlayerInstancedDataStoreTypes;
import com.cobblemon.mod.common.api.types.ElementalTypes;
import com.cobblemon.mod.common.api.types.tera.TeraTypes;
import com.cobblemon.mod.common.battles.BattleBuilder;
import com.cobblemon.mod.common.battles.BattleFormat;
import com.cobblemon.mod.common.battles.BattleRegistry;
import com.cobblemon.mod.common.battles.BattleStartResult;
import com.cobblemon.mod.common.battles.ErroredBattleStart;
import com.cobblemon.mod.common.battles.SuccessfulBattleStart;
import com.cobblemon.mod.common.entity.npc.NPCEntity;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.net.messages.client.SetClientPlayerDataPacket;
import com.cobblemon.mod.common.pokeball.PokeBall;
import com.cobblemon.mod.common.pokemon.Gender;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.pokemon.Species;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.impl.cobblemon.event.CobblemonEventBridge;
import de.waterdu.atlantis.mod.impl.common.battle.BattleCopies;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.battle.CobblemonBattle;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.entity.CobblemonPokemonEntity;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.entity.CobblemonTrainer;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.parsing.CobblemonPokemonSpec;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.CobblemonPokemon;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.CobblemonAbility;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.CobblemonElementalType;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.CobblemonGender;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.CobblemonNature;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.CobblemonPokeBall;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.CobblemonSpecies;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.CobblemonStatus;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.CobblemonTeraType;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.moves.CobblemonMoveCategory;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.moves.CobblemonMoveTemplate;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.stats.CobblemonStat;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.storage.CobblemonPC;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.storage.CobblemonParty;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.storage.CobblemonPokedex;
import de.waterdu.atlantis.mod.impl.util.ShowdownFormat;
import de.waterdu.atlantis.mod.impl.util.clause.TeamClause;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonFeature;
import de.waterdu.atlantis.mod.wrapper.pokemon.SpeciesNames;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleSettings;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.TrainerSettings;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattle;
import de.waterdu.atlantis.mod.wrapper.pokemon.entity.UPokemonEntity;
import de.waterdu.atlantis.mod.wrapper.pokemon.entity.UTrainer;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.util.config.Configurable;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import kotlin.Unit;
import net.minecraft.ResourceLocationException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Implements {@link PokemonDelegate} with Cobblemon.
 */
public class CobblemonProxy implements PokemonDelegate {

    private static final String FALLBACK_SPECIES = "bulbasaur";
    private static final List<String> TRAINER_AIS = List.of("0", "1", "2", "3", "4", "5");
    private static final ResourceLocation TRAINER_CLASS = ResourceLocation.fromNamespaceAndPath(Atlantis.ID, "trainer");
    private static final Set<UUID> NO_EXPERIENCE_BATTLES = ConcurrentHashMap.newKeySet();

    /**
     * Registers the Cobblemon event handlers with {@link CobblemonEventBridge#register()}.
     */
    @Override
    public void setup() {
        CobblemonEventBridge.register();
    }

    /**
     * Registers config serializers for Cobblemon species, moves, abilities and Poké Balls. A species is read from its
     * name or its Pokédex number and is written as its name.
     *
     * @param gson the Gson builder to register the serializers with
     */
    @Override
    public void registerConfigurableContexts(GsonBuilder gson) {
        Configurable.registerContext(gson, Species.class,
                (json, context) -> {
                    var primitive = json.getAsJsonPrimitive();
                    if (primitive.isNumber()) {
                        return PokemonSpecies.getByPokedexNumber(primitive.getAsInt(), Cobblemon.MODID);
                    }
                    return this.findSpecies(primitive.getAsString());
                },
                (src, context) -> new JsonPrimitive(src.getResourceIdentifier().getPath())
        );

        Configurable.registerContext(gson, MoveTemplate.class,
                (json, context) -> Moves.getByName(json.getAsString()),
                (src, context) -> new JsonPrimitive(src.getName())
        );

        Configurable.registerContext(gson, AbilityTemplate.class,
                (json, context) -> Abilities.get(json.getAsString()),
                (src, context) -> new JsonPrimitive(src.getName())
        );

        Configurable.registerContext(gson, PokeBall.class,
                (json, context) -> this.findPokeBall(json.getAsString()),
                (src, context) -> new JsonPrimitive(src.getName().getPath())
        );
    }

    /**
     * Gets the party of the player from the Cobblemon storage.
     *
     * @param player the player
     * @return the wrapped party
     */
    @Override
    public CobblemonParty party(PlayerReference player) {
        return new CobblemonParty(this.storage().getParty(player.uuid(), ServerUtils.registryAccess()));
    }

    /**
     * Gets the PC of the player from the Cobblemon storage.
     *
     * @param player the player
     * @return the wrapped PC
     */
    @Override
    public CobblemonPC pc(PlayerReference player) {
        return new CobblemonPC(this.storage().getPC(player.uuid(), ServerUtils.registryAccess()));
    }

    /**
     * Gets the Pokédex data of the player from the Cobblemon player data.
     *
     * @param player the player
     * @return the wrapped Pokédex
     */
    @Override
    public CobblemonPokedex pokedex(PlayerReference player) {
        return new CobblemonPokedex(Cobblemon.INSTANCE.getPlayerDataManager().getPokedexData(player.uuid()));
    }

    /**
     * Checks if the player selected a starter, from the Cobblemon player data.
     *
     * @param player the player
     * @return {@code true} if the player selected a starter
     */
    @Override
    public boolean hasChosenStarter(PlayerReference player) {
        return Cobblemon.INSTANCE.getPlayerDataManager().getGenericData(player.uuid()).getStarterSelected();
    }

    /**
     * Sets if the player selected a starter, in the Cobblemon player data, and sends the data to the player if they
     * are online, as Cobblemon's own restart command does.
     *
     * @param player the player
     * @param chosen {@code true} to mark the starter as selected
     */
    @Override
    public void setChosenStarter(PlayerReference player, boolean chosen) {
        var data = Cobblemon.INSTANCE.getPlayerDataManager().getGenericData(player.uuid());
        data.setStarterSelected(chosen);
        var entity = player.entity();
        if (entity != null) {
            CobblemonNetwork.INSTANCE.sendPacket(entity, new SetClientPlayerDataPacket(PlayerInstancedDataStoreTypes.INSTANCE.getGENERAL(), data.toClientData(), false));
        }
    }

    /**
     * Joins the specs and parses them as Cobblemon Pokémon properties.
     *
     * @param specs the parts of the spec
     * @return the wrapped spec
     */
    @Override
    public CobblemonPokemonSpec spec(String... specs) {
        return new CobblemonPokemonSpec(PokemonProperties.Companion.parse(TextUtils.concat(specs)));
    }

    /**
     * @return {@code =}, the separator between a key and its value in a Cobblemon spec
     */
    @Override
    public String specDelimiter() {
        return "=";
    }

    /**
     * Gets a species by name. The name is trimmed, put in lower case, and stripped of characters that are not valid
     * in a resource path.
     *
     * @param name the name of the species
     * @return the species, or the fallback species if no species has the name
     */
    @Override
    public CobblemonSpecies species(String name) {
        var species = this.findSpecies(name);
        return new CobblemonSpecies(species == null ? this.fallbackSpecies() : species);
    }

    /**
     * Gets a Cobblemon species by its Pokédex number.
     *
     * @param dex the Pokédex number
     * @return the species, or the fallback species if no species has the number
     */
    @Override
    public CobblemonSpecies species(int dex) {
        var species = PokemonSpecies.getByPokedexNumber(dex, Cobblemon.MODID);
        return new CobblemonSpecies(species == null ? this.fallbackSpecies() : species);
    }

    /**
     * Checks if a species has the name.
     *
     * @param name the name of the species
     * @return {@code true} if a species has the name
     */
    @Override
    public boolean hasSpecies(String name) {
        return this.findSpecies(name) != null;
    }

    /**
     * Gets every species that Cobblemon implements.
     *
     * @return the implemented species
     */
    @Override
    public List<CobblemonSpecies> allSpecies() {
        var species = new ArrayList<CobblemonSpecies>();
        for (var implemented : PokemonSpecies.getImplemented()) {
            species.add(new CobblemonSpecies(implemented));
        }
        return species;
    }

    /**
     * Gets a random species from Cobblemon.
     *
     * @return the random species
     */
    @Override
    public CobblemonSpecies randomSpecies() {
        return new CobblemonSpecies(PokemonSpecies.random());
    }

    /**
     * Gets an ability by name.
     *
     * @param name the name of the ability
     * @return the ability, or {@code null} if no ability has the name
     */
    @Override
    public @Nullable CobblemonAbility ability(String name) {
        var ability = Abilities.get(name);
        return ability == null ? null : new CobblemonAbility(ability);
    }

    /**
     * Gets every Cobblemon ability.
     *
     * @return the abilities
     */
    @Override
    public List<CobblemonAbility> abilities() {
        return Abilities.all().stream().map(CobblemonAbility::new).toList();
    }

    /**
     * Gets a move by name.
     *
     * @param name the name of the move
     * @return the move, or {@code null} if no move has the name
     */
    @Override
    public @Nullable CobblemonMoveTemplate move(String name) {
        var move = Moves.getByName(name);
        return move == null ? null : new CobblemonMoveTemplate(move);
    }

    /**
     * Gets every Cobblemon move.
     *
     * @return the moves
     */
    @Override
    public List<CobblemonMoveTemplate> moves() {
        return Moves.all().stream().map(CobblemonMoveTemplate::new).toList();
    }

    /**
     * Gets a Poké Ball by name. A name without a namespace uses the Cobblemon namespace.
     *
     * @param name the name or resource location of the Poké Ball
     * @return the Poké Ball, or {@code null} if no Poké Ball has the name
     */
    @Override
    public @Nullable CobblemonPokeBall pokeBall(String name) {
        var ball = this.findPokeBall(name);
        return ball == null ? null : new CobblemonPokeBall(ball);
    }

    /**
     * Gets every Cobblemon Poké Ball.
     *
     * @return the Poké Balls
     */
    @Override
    public List<CobblemonPokeBall> pokeBalls() {
        return PokeBalls.all().stream().map(CobblemonPokeBall::new).toList();
    }

    /**
     * Gets an elemental type by name.
     *
     * @param name the name of the type
     * @return the type, or {@code null} if no type has the name
     */
    @Override
    public @Nullable CobblemonElementalType elementalType(String name) {
        var type = ElementalTypes.get(name);
        return type == null ? null : new CobblemonElementalType(type);
    }

    /**
     * Gets every Cobblemon elemental type.
     *
     * @return the elemental types
     */
    @Override
    public List<CobblemonElementalType> elementalTypes() {
        return ElementalTypes.all().stream().map(CobblemonElementalType::new).toList();
    }

    /**
     * Gets a Tera type by name. The name is trimmed and put in lower case.
     *
     * @param name the name of the Tera type
     * @return the Tera type, or {@code null} if no Tera type has the name or the name is not a valid resource path
     */
    @Override
    public @Nullable CobblemonTeraType teraType(String name) {
        try {
            var type = TeraTypes.get(name.trim().toLowerCase(Locale.ROOT));
            return type == null ? null : new CobblemonTeraType(type);
        } catch (ResourceLocationException e) {
            return null;
        }
    }

    /**
     * Gets every Cobblemon Tera type.
     *
     * @return the Tera types
     */
    @Override
    public List<CobblemonTeraType> teraTypes() {
        var types = new ArrayList<CobblemonTeraType>();
        TeraTypes.INSTANCE.forEach(type -> types.add(new CobblemonTeraType(type)));
        return types;
    }

    /**
     * Gets a stat by name with {@link CobblemonStat#of}.
     *
     * @param name the name of the stat
     * @return the stat, or {@code null} if no stat has the name
     */
    @Override
    public @Nullable CobblemonStat stat(String name) {
        return CobblemonStat.of(name);
    }

    /**
     * Gets every Cobblemon stat.
     *
     * @return the stats
     */
    @Override
    public List<CobblemonStat> stats() {
        return CobblemonStat.all();
    }

    /**
     * Gets the stats that are permanent.
     *
     * @return the stats for which {@link CobblemonStat#isPermanent} is {@code true}
     */
    @Override
    public List<CobblemonStat> permanentStats() {
        return CobblemonStat.all().stream().filter(CobblemonStat::isPermanent).toList();
    }

    /**
     * Gets a nature by name, in the Cobblemon namespace. The name is trimmed and put in lower case.
     *
     * @param name the name of the nature
     * @return the nature, or {@code null} if no nature has the name
     */
    @Override
    public @Nullable CobblemonNature nature(String name) {
        var resource = ResourceLocation.tryBuild(Cobblemon.MODID, name.trim().toLowerCase(Locale.ROOT));
        var nature = resource == null ? null : Natures.getNature(resource);
        return nature == null ? null : new CobblemonNature(nature);
    }

    /**
     * Gets every Cobblemon nature.
     *
     * @return the natures
     */
    @Override
    public List<CobblemonNature> natures() {
        return Natures.all().stream().map(CobblemonNature::new).toList();
    }

    /**
     * Gets a random nature from Cobblemon.
     *
     * @return the random nature
     */
    @Override
    public CobblemonNature randomNature() {
        return new CobblemonNature(Natures.getRandomNature());
    }

    /**
     * Gets a gender by name, ignoring case.
     *
     * @param name the name of the gender
     * @return the gender, or {@code null} if no gender has the name
     */
    @Override
    public @Nullable CobblemonGender gender(String name) {
        for (var gender : Gender.values()) {
            if (gender.name().equalsIgnoreCase(name)) {
                return new CobblemonGender(gender);
            }
        }
        return null;
    }

    /**
     * Gets every Cobblemon gender.
     *
     * @return the genders
     */
    @Override
    public List<CobblemonGender> genders() {
        var genders = new ArrayList<CobblemonGender>();
        for (var gender : Gender.values()) {
            genders.add(new CobblemonGender(gender));
        }
        return genders;
    }

    /**
     * Gets a status by name, ignoring case.
     *
     * @param name the name of the status
     * @return the status, or {@code null} if no status has the name
     */
    @Override
    public @Nullable CobblemonStatus status(String name) {
        for (var status : CobblemonStatus.all()) {
            if (status.name().equalsIgnoreCase(name)) {
                return status;
            }
        }
        return null;
    }

    /**
     * Gets every status from {@link CobblemonStatus#all()}.
     *
     * @return the statuses
     */
    @Override
    public List<CobblemonStatus> statuses() {
        return CobblemonStatus.all();
    }

    /**
     * Gets a move category by name. The name is put in lower case.
     *
     * @param name the name of the category
     * @return the category, or {@code null} if no category has the name
     */
    @Override
    public @Nullable CobblemonMoveCategory moveCategory(String name) {
        var category = DamageCategories.INSTANCE.get(name.toLowerCase(Locale.ROOT));
        return category == null ? null : new CobblemonMoveCategory(category);
    }

    /**
     * Gets the physical, special and status move categories.
     *
     * @return the three move categories, in that order
     */
    @Override
    public List<CobblemonMoveCategory> moveCategories() {
        var categories = DamageCategories.INSTANCE;
        return List.of(
                new CobblemonMoveCategory(categories.getPHYSICAL()),
                new CobblemonMoveCategory(categories.getSPECIAL()),
                new CobblemonMoveCategory(categories.getSTATUS())
        );
    }

    /**
     * Loads a Pokémon from NBT. If the tag is not valid, logs an error and creates a level 5 Pokémon of the fallback
     * species.
     *
     * @param tag the NBT of the Pokémon
     * @return the loaded Pokémon, or the fallback Pokémon
     */
    @Override
    public CobblemonPokemon pokemonFromTag(CompoundTag tag) {
        try {
            return this.parsePokemon(tag);
        } catch (IllegalArgumentException e) {
            AtlantisLogger.error("Failed to parse Cobblemon Pokémon data from tag: {}, {}", e.getMessage(), tag);
            return new CobblemonPokemon(this.fallbackSpecies().create(5));
        }
    }

    /**
     * Loads a Pokémon from JSON. If the JSON is not valid, logs an error and creates a level 5 Pokémon of the fallback
     * species.
     *
     * @param json the JSON object of the Pokémon
     * @return the loaded Pokémon, or the fallback Pokémon
     */
    @Override
    public CobblemonPokemon pokemonFromJson(JsonElement json) {
        try {
            return this.parsePokemon(json);
        } catch (IllegalArgumentException e) {
            AtlantisLogger.error("Failed to parse Cobblemon Pokémon data from json: {}, {}", e.getMessage(), json);
            return new CobblemonPokemon(this.fallbackSpecies().create(5));
        }
    }

    /**
     * Loads a Pokémon from NBT.
     *
     * @param tag the NBT of the Pokémon
     * @return the loaded Pokémon
     * @throws IllegalArgumentException if Cobblemon cannot read the tag, for example because the species is missing or the
     *     level is above the maximum of the config
     */
    @Override
    public CobblemonPokemon parsePokemon(CompoundTag tag) {
        return this.parse(() -> Pokemon.Companion.loadFromNBT(ServerUtils.registryAccess(), tag));
    }

    /**
     * Loads a Pokémon from JSON.
     *
     * @param json the JSON object of the Pokémon
     * @return the loaded Pokémon
     * @throws IllegalArgumentException if the JSON is not an object, or Cobblemon cannot read it
     */
    @Override
    public CobblemonPokemon parsePokemon(JsonElement json) {
        return this.parse(() -> Pokemon.Companion.loadFromJSON(ServerUtils.registryAccess(), json.getAsJsonObject()));
    }

    /**
     * Loads a Pokémon and turns each failure into one kind of exception. Kotlin code can throw checked exceptions without
     * declaring them, so this catches every exception.
     *
     * @param load loads the Pokémon
     * @return the loaded Pokémon
     * @throws IllegalArgumentException if the load fails
     */
    private CobblemonPokemon parse(Supplier<Pokemon> load) {
        try {
            return new CobblemonPokemon(load.get());
        } catch (Exception e) {
            throw new IllegalArgumentException("Cobblemon cannot read the Pokémon: " + e, e);
        }
    }

    /**
     * Wraps the entity if it is a Cobblemon Pokémon entity.
     *
     * @param entity the entity
     * @return the wrapped entity, or {@code null} if the entity is not a Pokémon
     */
    @Override
    public @Nullable CobblemonPokemonEntity pokemonEntity(Entity entity) {
        return entity instanceof PokemonEntity pokemon ? new CobblemonPokemonEntity(pokemon) : null;
    }

    /**
     * Gets the battle that the player takes part in, from the Cobblemon battle registry.
     *
     * @param player the player
     * @return the battle, or {@code null} if the player is not in a battle
     */
    @Override
    public @Nullable CobblemonBattle battle(ServerPlayer player) {
        var battle = BattleRegistry.getBattleByParticipatingPlayer(player);
        return battle == null ? null : new CobblemonBattle(battle);
    }

    /**
     * Starts a battle between the player and the wild Pokémon. The future is already complete.
     *
     * @param player the player
     * @param wild the wild Pokémon entity
     * @return the battle, or {@code null} if the battle did not start
     */
    @Override
    public CompletableFuture<@Nullable UBattle<?>> startWildBattle(ServerPlayer player, UPokemonEntity<?> wild) {
        var result = BattleBuilder.INSTANCE.pve(player, (PokemonEntity) wild.dereference());
        return CompletableFuture.completedFuture(result instanceof SuccessfulBattleStart start ? new CobblemonBattle(start.getBattle()) : null);
    }

    /**
     * Starts a battle between two players. The future is already complete. If the battle does not start, both players
     * get the error.
     *
     * @param player1 the first player
     * @param team1 the team of the first player, or {@code null} for their party
     * @param player2 the second player
     * @param team2 the team of the second player, or {@code null} for their party
     * @param settings the battle settings
     * @return the battle, or {@code null} if the battle did not start
     */
    @Override
    public CompletableFuture<@Nullable UBattle<?>> startPlayerBattle(ServerPlayer player1, @Nullable List<? extends UPokemon<?>> team1, ServerPlayer player2, @Nullable List<? extends UPokemon<?>> team2, BattleSettings settings) {
        var heal = settings.fullHeal() && !this.isInBattle(player1) && !this.isInBattle(player2);
        var party1 = this.battleParty(player1, team1, settings, 0, heal);
        var party2 = this.battleParty(player2, team2, settings, 1, heal);
        BattleStartResult result;
        try {
            result = BattleBuilder.INSTANCE.pvp1v1(player1, player2, null, null, this.battleFormat(settings), this.cloneParties(settings), false,
                    player -> player.getUUID().equals(player1.getUUID()) ? party1.store() : party2.store());
        } finally {
            party1.restore().run();
            party2.restore().run();
        }

        this.trackExperience(result, settings);
        return CompletableFuture.completedFuture(this.battle(result, player1, player2));
    }

    /**
     * Starts a battle between the player and the trainer. The future is already complete. The trainer battles with
     * healed copies of its team, trimmed to the team size and lowered to the level cap, from a party that is put back
     * as soon as the battle started, so the party of the NPC does not change. The skill of the NPC comes from the
     * trainer AI during the battle and is put back when the battle ends.
     *
     * @param player the player
     * @param team the team of the player, or {@code null} for their party
     * @param trainer the trainer
     * @param trainerSettings the trainer settings
     * @param settings the battle settings
     * @return the battle, or {@code null} if the trainer is not a Cobblemon trainer, is in a battle, or the battle did
     *     not start
     */
    @Override
    public CompletableFuture<@Nullable UBattle<?>> startTrainerBattle(ServerPlayer player, @Nullable List<? extends UPokemon<?>> team, UTrainer<?> trainer, TrainerSettings trainerSettings, BattleSettings settings) {
        if (!(trainer instanceof CobblemonTrainer cobblemonTrainer) || trainer.isInBattle()) {
            return CompletableFuture.completedFuture(null);
        }

        var npc = cobblemonTrainer.dereference();
        var temporary = new NPCPartyStore(npc);
        var slot = 0;
        for (var pokemon : cobblemonTrainer.team()) {
            if (slot >= Math.min(settings.teamSize(), 6)) {
                break;
            }

            var copy = pokemon.copy();
            if (settings.hasLevelCap() && !settings.raiseToCap() && copy.level() > settings.levelCap()) {
                copy.setLevel(settings.levelCap());
            }

            copy.heal();
            temporary.set(slot++, CobblemonPokemon.unwrap(copy));
        }

        var oldSkill = npc.getSkill();
        var skill = this.skill(trainerSettings.ai());
        if (skill != null) {
            npc.setSkill(skill);
        }

        var original = npc.getParty();
        var party = this.battleParty(player, team, settings, 0, settings.fullHeal() && !this.isInBattle(player));
        BattleStartResult result;
        try {
            npc.setParty(temporary);
            result = BattleBuilder.INSTANCE.pvn(player, npc, null, this.battleFormat(settings), this.cloneParties(settings), false, party.store());
        } finally {
            npc.setParty(original);
            party.restore().run();
        }

        if (result instanceof SuccessfulBattleStart start) {
            start.getBattle().getOnEndHandlers().add(battle -> {
                npc.setSkill(oldSkill);
                return Unit.INSTANCE;
            });
        } else {
            npc.setSkill(oldSkill);
        }

        this.trackExperience(result, settings);
        return CompletableFuture.completedFuture(this.battle(result, player));
    }

    /**
     * Spawns a persistent NPC with the NPC class {@code atlantis:trainer}, which Atlantis ships as data, and an empty
     * party. The NPC cannot move, despawn or take damage, and has no interaction. A registered class keeps these after
     * the NPC is saved and loaded again.
     *
     * @param level the level to spawn in
     * @param position the position of the NPC
     * @param yaw the yaw of the body and the head
     * @param name the custom name of the NPC
     * @return the spawned trainer
     */
    @Override
    public CobblemonTrainer spawnTrainer(ServerLevel level, Vec3 position, float yaw, Component name) {
        var npc = new NPCEntity(level);
        var npcClass = NPCClasses.getByIdentifier(TRAINER_CLASS);
        if (npcClass == null) {
            AtlantisLogger.warn("The NPC class {} is not loaded, the trainer uses Cobblemon's dummy class", TRAINER_CLASS);
            npcClass = NPCClasses.INSTANCE.dummy();
            npcClass.setCanDespawn(false);
            npcClass.setInteraction(new NoneNPCInteractionConfiguration());
        }

        npc.setNpc(npcClass);
        npc.moveTo(position.x, position.y, position.z, yaw, 0F);
        npc.setYHeadRot(yaw);
        npc.initialize(1);
        npc.setCustomName(name);
        npc.setMovable(false);
        npc.setInvulnerable(Boolean.TRUE);
        npc.setPersistenceRequired();
        npc.setParty(new NPCPartyStore(npc));
        level.addFreshEntity(npc);

        return new CobblemonTrainer(npc);
    }

    /**
     * Wraps the entity if it is a Cobblemon NPC.
     *
     * @param entity the entity
     * @return the wrapped trainer, or {@code null} if the entity is not an NPC
     */
    @Override
    public @Nullable CobblemonTrainer trainer(Entity entity) {
        return entity instanceof NPCEntity npc ? new CobblemonTrainer(npc) : null;
    }

    /**
     * Checks if Cobblemon supports the feature. Trainer battles, level caps, raising to the cap, battle AI and
     * in-battle clauses are supported.
     *
     * @param feature the feature to check
     * @return {@code true} if the feature is supported
     */
    @Override
    public boolean supports(PokemonFeature feature) {
        return switch (feature) {
            case TRAINER_BATTLES, LEVEL_CAP, RAISE_TO_CAP, BATTLE_AI, IN_BATTLE_CLAUSES -> true;
            case TEAM_PREVIEW, TEAM_SELECTION_SCREEN, TURN_TIMER, BOSS_TIERS, BATTLE_GIMMICKS -> false;
        };
    }

    /**
     * @return the default team clauses, {@link TeamClause#DEFAULTS}
     */
    @Override
    public List<TeamClause> battleClauses() {
        return TeamClause.DEFAULTS;
    }

    /**
     * @return the skill levels {@code 0} to {@code 5} of a Cobblemon NPC, as strings
     */
    @Override
    public List<String> trainerAIs() {
        return TRAINER_AIS;
    }

    /**
     * Finds a held item by its Showdown name, first in the Cobblemon namespace, then in the Minecraft namespace.
     *
     * @param name the Showdown name of the item
     * @return the item, or {@link ItemStack#EMPTY} if no item has the name
     */
    @Override
    public ItemStack showdownItem(String name) {
        return ShowdownFormat.item(name, Cobblemon.MODID, "minecraft");
    }

    /**
     * Parses a trainer AI as an NPC skill level.
     *
     * @param ai the trainer AI, or {@code null} for none
     * @return the skill level, clamped to {@code 0} to {@code 5}, or {@code null} if the AI is {@code null} or not a
     *     number
     */
    private @Nullable Integer skill(@Nullable String ai) {
        if (ai == null) {
            return null;
        }

        try {
            return Math.clamp(Integer.parseInt(ai.trim()), 0, 5);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Checks if Cobblemon must clone the parties when it builds the battle teams. This is so when the settings raise
     * the Pokémon to the level cap, because Cobblemon changes the level of the Pokémon it adjusts. Cobblemon has one
     * flag for both sides, so {@link #battleParty} makes the copies of a side that clones its team, and of a side with
     * a cap that lowers levels. A copy that Cobblemon does not clone again earns experience as a real Pokémon does
     * ({@code PlayerBattleActor.awardExperience} gives experience only when the battle Pokémon is its original), so
     * a side that keeps its experience gets it.
     *
     * @param settings the battle settings
     * @return {@code true} if the battle must clone the parties
     */
    private boolean cloneParties(BattleSettings settings) {
        return settings.hasLevelCap() && settings.raiseToCap();
    }

    /**
     * Stops the battle from giving experience if the settings give none, until the battle ends.
     *
     * @param result the result of the battle start
     * @param settings the battle settings
     */
    private void trackExperience(BattleStartResult result, BattleSettings settings) {
        if (!settings.experience() && result instanceof SuccessfulBattleStart start) {
            var id = start.getBattle().getBattleId();
            NO_EXPERIENCE_BATTLES.add(id);
            start.getBattle().getOnEndHandlers().add(battle -> {
                NO_EXPERIENCE_BATTLES.remove(id);
                return Unit.INSTANCE;
            });
        }
    }

    /**
     * Checks if a battle gives experience.
     *
     * @param battle the battle
     * @return {@code false} if Atlantis started the battle with settings that give no experience
     */
    public static boolean givesExperience(PokemonBattle battle) {
        return !NO_EXPERIENCE_BATTLES.contains(battle.getBattleId());
    }

    /**
     * Creates the Gen 9 battle format for the settings. Adds the Showdown rule of each team clause in the settings. If
     * the settings raise Pokémon to the level cap, the format adjusts levels to the cap.
     *
     * @param settings the battle settings
     * @return the battle format
     */
    private BattleFormat battleFormat(BattleSettings settings) {
        var base = switch (settings.format()) {
            case SINGLES -> BattleFormat.Companion.getGEN_9_SINGLES();
            case DOUBLES -> BattleFormat.Companion.getGEN_9_DOUBLES();
            case TRIPLES -> BattleFormat.Companion.getGEN_9_TRIPLES();
        };
        var rules = new LinkedHashSet<>(base.getRuleSet());
        for (var id : settings.clauses()) {
            if (this.battleClause(id) instanceof TeamClause clause && clause.showdownRule() != null) {
                rules.add(clause.showdownRule());
            }
        }

        var adjustLevel = settings.hasLevelCap() && settings.raiseToCap() ? settings.levelCap() : -1;
        return base.copy(base.getMod(), base.getBattleType(), rules, base.getGen(), adjustLevel);
    }

    /**
     * Makes the party that a player battles with. This is their real party when no change is necessary. A team or a
     * team size makes a temporary store: with the real Pokémon, whose store places are put back by
     * {@link BattleParty#restore()} after the battle started, or with copies when the team of the side is cloned or a
     * level cap lowers a level. If the side clones its team and keeps its experience, {@link BattleCopies} remembers
     * each copy, so that {@code CobblemonEventBridge} gives the experience of the copy to the real Pokémon when the
     * battle ends.
     *
     * <p>A full heal is done here and not by Cobblemon, which heals only the Pokémon that fight. These are copies when a
     * level cap applies, also on a side that does not clone its team, so the real Pokémon would not be healed. Here, a side
     * that does not clone its team heals the real Pokémon first, and the copies are made from them.
     *
     * @param player the player
     * @param team the team of the player, or {@code null} for their party
     * @param settings the battle settings
     * @param side the side of the player, {@code 0} or {@code 1}
     * @param heal {@code true} to heal the team, which must not happen when Cobblemon refuses the battle because a player is in
     *     another one
     * @return the party and the action that puts the store places of the real Pokémon back
     */
    private BattleParty battleParty(ServerPlayer player, @Nullable List<? extends UPokemon<?>> team, BattleSettings settings, int side, boolean heal) {
        var party = Cobblemon.INSTANCE.getStorage().getParty(player);
        var members = new ArrayList<UPokemon<?>>();
        if (team == null) {
            for (var pokemon : party) {
                members.add(new CobblemonPokemon(pokemon));
            }
        } else {
            members.addAll(team);
        }

        var size = Math.min(members.size(), Math.clamp(settings.teamSize(), 0, 6));
        if (heal && !settings.cloneTeam(side)) {
            members.subList(0, size).forEach(UPokemon::heal);
        }

        var capped = settings.hasLevelCap() && !settings.raiseToCap() && members.stream().anyMatch(pokemon -> pokemon.level() > settings.levelCap());
        var clone = settings.cloneTeam(side);
        if (team == null && !capped && !clone && members.size() <= settings.teamSize()) {
            return new BattleParty(party, () -> {});
        }

        var copies = capped || clone;
        var keep = clone && settings.experience() && settings.keepsExperience(side);
        var store = new PartyStore(UUID.randomUUID());
        var restores = new ArrayList<Runnable>();
        for (var slot = 0; slot < size; slot++) {
            Pokemon pokemon;
            if (copies) {
                var copy = members.get(slot).copy();
                if (capped && copy.level() > settings.levelCap()) {
                    copy.setLevel(settings.levelCap());
                }

                if (heal) {
                    copy.heal();
                }

                pokemon = CobblemonPokemon.unwrap(copy);
                if (keep) {
                    BattleCopies.track(pokemon, members.get(slot), copy.experience());
                }
            } else {
                pokemon = CobblemonPokemon.unwrap(members.get(slot));
                var coordinates = pokemon.getStoreCoordinates().get();
                restores.add(() -> pokemon.getStoreCoordinates().set(coordinates));
            }

            store.set(slot, pokemon);
        }

        return new BattleParty(store, () -> restores.forEach(Runnable::run));
    }

    /**
     * Holds the party that a player battles with.
     *
     * @param store the party store
     * @param restore puts the store places of the real Pokémon in a temporary store back
     */
    private record BattleParty(PartyStore store, Runnable restore) {}

    /**
     * Wraps the battle of a successful start. If the start failed with an error, sends the error to each player.
     *
     * @param result the result of the battle start
     * @param players the players that get the error
     * @return the battle, or {@code null} if the battle did not start
     */
    private @Nullable CobblemonBattle battle(BattleStartResult result, ServerPlayer... players) {
        if (result instanceof SuccessfulBattleStart start) {
            return new CobblemonBattle(start.getBattle());
        }

        if (result instanceof ErroredBattleStart errored) {
            for (var player : players) {
                errored.sendTo(player, component -> component);
            }
        }

        return null;
    }

    /**
     * @return the Cobblemon storage manager
     */
    private PokemonStoreManager storage() {
        return Cobblemon.INSTANCE.getStorage();
    }

    /**
     * Finds a species by name, in the Cobblemon namespace. It tries the name as an identifier (trimmed, in lower case,
     * without characters that are not valid in a resource path), then its key from {@link SpeciesNames#key(String)} as
     * an identifier, and then compares the key with the identifier, the name and the translated name of each species.
     * So each name that the lookup suggests finds its species, such as {@code Mr. Mime}, {@code Ho-Oh},
     * {@code Nidoran♀} and {@code Farfetch'd}.
     *
     * @param name the name of the species
     * @return the species, or {@code null} if no species has the name
     */
    private @Nullable Species findSpecies(String name) {
        var resource = ResourceLocation.tryBuild(Cobblemon.MODID, name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", ""));
        var direct = resource == null ? null : PokemonSpecies.getByIdentifier(resource);
        if (direct != null) {
            return direct;
        }

        var key = SpeciesNames.key(name);
        if (key.isEmpty()) {
            return null;
        }

        var byKey = PokemonSpecies.getByIdentifier(ResourceLocation.fromNamespaceAndPath(Cobblemon.MODID, key));
        if (byKey != null) {
            return byKey;
        }

        for (var species : PokemonSpecies.getSpecies()) {
            if (SpeciesNames.matches(name, species.getResourceIdentifier().getPath(), species.getName(), species.getTranslatedName().getString())) {
                return species;
            }
        }

        return null;
    }

    /**
     * Finds a Poké Ball by name. The name is trimmed and put in lower case. A name without a namespace uses the
     * Cobblemon namespace.
     *
     * @param name the name or resource location of the Poké Ball
     * @return the Poké Ball, or {@code null} if no Poké Ball has the name
     */
    private @Nullable PokeBall findPokeBall(String name) {
        var trimmed = name.trim().toLowerCase(Locale.ROOT);
        var resource = trimmed.contains(":") ? ResourceLocation.tryParse(trimmed) : ResourceLocation.tryBuild(Cobblemon.MODID, trimmed);
        return resource == null ? null : PokeBalls.getPokeBall(resource);
    }

    /**
     * Gets the species to use when a lookup fails.
     *
     * @return Bulbasaur, or a random species if Bulbasaur is not registered
     */
    private Species fallbackSpecies() {
        var species = this.findSpecies(FALLBACK_SPECIES);
        return species == null ? PokemonSpecies.random() : species;
    }
}
