package de.waterdu.atlantis.mod.impl.util;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.properties.UForm;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.properties.UGender;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.properties.USpecies;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.properties.moves.UMoveTemplate;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.properties.moves.UMoveset;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.properties.stats.UStat;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.properties.stats.UStatsStore;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Reads and writes the Pokémon Showdown team text format through the {@link PokemonDelegate} wrappers.
 * <p>
 * Based on the team import and export in <a href="https://github.com/smogon/pokemon-showdown">Pokémon Showdown</a>,
 * Copyright Smogon, issued under <a href="https://github.com/smogon/pokemon-showdown/blob/master/LICENSE">The MIT License</a>.
 */
public final class ShowdownFormat {

    private static final String[] STAT_NAMES = {"HP", "Atk", "Def", "SpA", "SpD", "Spe"};
    private static final String[] STATS = {UStat.HP, UStat.ATTACK, UStat.DEFENCE, UStat.SPECIAL_ATTACK, UStat.SPECIAL_DEFENCE, UStat.SPEED};
    private static final int DEFAULT_LEVEL = 100;
    private static final int MAX_IV = 31;
    private static final int MAX_FRIENDSHIP = 255;

    private ShowdownFormat() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Parses every set in the text. Skips sets whose species it cannot find.
     *
     * @param formAliases maps Showdown forme names to the mod's form names, matched case-insensitively
     */
    public static List<UPokemon<?>> read(PokemonDelegate delegate, String text, Map<String, String> formAliases) {
        var pokemon = new ArrayList<UPokemon<?>>();
        var block = new ArrayList<String>();
        for (var line : text.replace("\r", "").split("\n")) {
            var trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.equals("---") || trimmed.startsWith("===")) {
                read(delegate, block, formAliases, pokemon);
                block.clear();
            } else {
                block.add(trimmed);
            }
        }

        read(delegate, block, formAliases, pokemon);
        return pokemon;
    }

    /**
     * Parses one set and adds the Pokémon to {@code into}. Does nothing if the lines are empty or the species is not
     * found.
     *
     * @param delegate the Pokémon delegate that creates the Pokémon
     * @param lines the lines of the set. The first line is the header.
     * @param formAliases maps Showdown forme names to the mod's form names
     * @param into the list to add the Pokémon to
     */
    private static void read(PokemonDelegate delegate, List<String> lines, Map<String, String> formAliases, List<UPokemon<?>> into) {
        if (lines.isEmpty()) {
            return;
        }

        var set = new ShowdownSet();
        set.readHeader(lines.getFirst());

        for (var i = 1; i < lines.size(); i++) {
            set.readLine(lines.get(i));
        }

        var pokemon = set.create(delegate, formAliases);
        if (pokemon != null) {
            into.add(pokemon);
        }
    }

    /**
     * Writes each Pokémon of the team as a Showdown set, with a blank line after each set.
     *
     * @param team the team to write
     * @return the team in the Showdown text format
     */
    public static String write(List<? extends UPokemon<?>> team) {
        var out = new StringBuilder();
        for (var pokemon : team) {
            out.append(write(pokemon)).append('\n');
        }
        return out.toString();
    }

    /**
     * Writes the Pokémon as a Showdown set. The level and the happiness are left out when they have the default
     * values of 100 and 255.
     *
     * @param pokemon the Pokémon to write
     * @return the set in the Showdown text format, with a line break after each line
     */
    public static String write(UPokemon<?> pokemon) {
        var out = new StringBuilder();

        var name = speciesName(pokemon);
        var nickname = pokemon.nickname();
        if (nickname != null && !nickname.isBlank() && !nickname.equals(pokemon.species().displayName().getString())) {
            out.append(nickname).append(" (").append(name).append(')');
        } else {
            out.append(name);
        }

        if (pokemon.gender().isMale()) {
            out.append(" (M)");
        } else if (pokemon.gender().isFemale()) {
            out.append(" (F)");
        }

        var held = pokemon.heldItem();
        if (!held.isEmpty()) {
            out.append(" @ ").append(held.getHoverName().getString());
        }

        out.append('\n');
        out.append("Ability: ").append(pokemon.ability().displayName().getString()).append('\n');

        if (pokemon.level() != DEFAULT_LEVEL) {
            out.append("Level: ").append(pokemon.level()).append('\n');
        }

        if (pokemon.isShiny()) {
            out.append("Shiny: Yes\n");
        }

        if (pokemon.friendship() != MAX_FRIENDSHIP) {
            out.append("Happiness: ").append(pokemon.friendship()).append('\n');
        }

        out.append("Poke Ball: ").append(pokemon.pokeBall().displayName().getString()).append('\n');

        if (pokemon.hasGigantamaxFactor()) {
            out.append("Gigantamax: Yes\n");
        }

        var teraType = pokemon.teraType();
        if (teraType != null) {
            out.append("Tera Type: ").append(teraType.displayName().getString()).append('\n');
        }

        out.append("EVs: ").append(stats(pokemon.evs())).append('\n');
        out.append(pokemon.effectiveNature().displayName().getString()).append(" Nature\n");
        out.append("IVs: ").append(stats(pokemon.ivs())).append('\n');

        for (var move : pokemon.moveset().moves()) {
            out.append("- ").append(move.template().displayName().getString()).append('\n');
        }

        return out.toString();
    }

    /**
     * Gets the Showdown species name of the Pokémon, such as {@code Rotom-Wash}.
     *
     * @param pokemon the Pokémon
     * @return the species name, followed by {@code -} and the capitalized form name if the form is not the default
     */
    private static String speciesName(UPokemon<?> pokemon) {
        var species = pokemon.species().displayName().getString();
        var form = pokemon.form();
        if (form.name().equalsIgnoreCase(pokemon.species().defaultForm().name()) || form.name().isBlank()) {
            return species;
        }

        return species + "-" + capitalise(form.name());
    }

    /**
     * Writes the stats in the Showdown format, such as {@code 252 Atk / 4 SpD / 252 Spe}. Skips stats that the
     * Pokémon mod does not have.
     *
     * @param store the EVs or IVs to write
     * @return the stats, separated by slashes
     */
    private static String stats(UStatsStore<?> store) {
        var parts = new ArrayList<String>();
        var delegate = Mods.pokemon();
        for (var i = 0; i < STATS.length; i++) {
            var stat = delegate.stat(STATS[i]);
            if (stat != null) {
                parts.add(store.get(stat) + " " + STAT_NAMES[i]);
            }
        }
        return String.join(" / ", parts);
    }

    /**
     * Changes underscores to hyphens and makes the first letter of each word upper case.
     *
     * @param text the text to capitalize
     * @return the words, joined with {@code -}
     */
    private static String capitalise(String text) {
        var words = text.replace('_', '-').split("-");
        var out = new ArrayList<String>();
        for (var word : words) {
            out.add(word.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1));
        }
        return String.join("-", out);
    }

    /**
     * Returns {@code text} and its common identifier spellings, such as {@code Swords Dance}, {@code swordsdance}
     * and {@code swords_dance}.
     */
    public static List<String> variants(String text) {
        var trimmed = text.trim();
        var lower = trimmed.toLowerCase(Locale.ROOT).replace("é", "e");
        var variants = new ArrayList<String>();
        variants.add(trimmed);
        variants.add(lower);
        variants.add(lower.replaceAll("[^a-z0-9]", ""));
        variants.add(lower.replaceAll("[^a-z0-9]+", "_"));
        variants.add(trimmed.replace(" ", ""));

        return variants.stream().distinct().toList();
    }

    /**
     * Calls {@code finder} with each of the {@link #variants(String)} of {@code name} in turn.
     *
     * @return the first result that is not null, or null if no variant matches
     */
    public static <T> @Nullable T lookup(Function<String, @Nullable T> finder, String name) {
        for (var variant : variants(name)) {
            var found = finder.apply(variant);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /**
     * Finds a form of the species by its Showdown forme name. Tries the aliases of the forme first, then the forme
     * itself. Each name is matched by its {@link #variants(String)}, then by its letters and digits only.
     *
     * @param species the species
     * @param forme the Showdown forme name, such as {@code Alola}
     * @param formAliases maps Showdown forme names to the mod's form names, matched case-insensitively
     * @return the form, or {@code null} if no form matches
     */
    private static @Nullable UForm<?> findForm(USpecies<?> species, String forme, Map<String, String> formAliases) {
        var names = new ArrayList<String>();
        formAliases.entrySet().stream().filter(entry -> entry.getKey().equalsIgnoreCase(forme)).map(Map.Entry::getValue).forEach(names::add);
        names.add(forme);

        for (var name : names) {
            var form = lookup(species::form, name);
            if (form != null) {
                return form;
            }

            var wanted = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
            for (var candidate : species.forms()) {
                if (candidate.name().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "").equals(wanted)) {
                    return candidate;
                }
            }
        }

        return null;
    }

    /**
     * Holds the values of one Showdown set while it is parsed.
     */
    private static final class ShowdownSet {

        private String species = "";
        private @Nullable String nickname;
        private @Nullable String gender;
        private @Nullable String item;
        private @Nullable String ability;
        private int level = DEFAULT_LEVEL;
        private boolean shiny;
        private int friendship = MAX_FRIENDSHIP;
        private @Nullable String pokeBall;
        private @Nullable String nature;
        private boolean gigantamax;
        private @Nullable String teraType;
        private int dynamaxLevel = -1;
        private final Map<String, Integer> evs = new LinkedHashMap<>();
        private final Map<String, Integer> ivs = new LinkedHashMap<>();
        private final List<String> moves = new ArrayList<>();

        /**
         * Reads the nickname, the species, the gender and the held item from the first line of the set, such as
         * {@code Nick (Garchomp) (M) @ Choice Scarf}.
         *
         * @param line the first line of the set
         */
        private void readHeader(String line) {
            var parts = line.split(" @ ", 2);
            if (parts.length > 1) {
                this.item = parts[1].trim();
            }

            var name = parts[0].trim();
            if (name.endsWith(" (M)")) {
                this.gender = UGender.MALE;
                name = name.substring(0, name.length() - 4).trim();
            } else if (name.endsWith(" (F)")) {
                this.gender = UGender.FEMALE;
                name = name.substring(0, name.length() - 4).trim();
            }

            if (name.endsWith(")") && name.contains("(")) {
                var open = name.lastIndexOf('(');
                this.species = name.substring(open + 1, name.length() - 1).trim();
                this.nickname = name.substring(0, open).trim();
            } else {
                this.species = name;
            }
        }

        /**
         * Reads one line of the set after the header, such as an ability, EV, nature or move line. Ignores lines that
         * it does not know.
         *
         * @param line the trimmed line
         */
        private void readLine(String line) {
            if (line.startsWith("Ability: ") || line.startsWith("Trait: ")) {
                this.ability = value(line);
            } else if (line.startsWith("Level: ")) {
                this.level = integer(value(line), this.level);
            } else if (line.startsWith("Shiny: ")) {
                this.shiny = value(line).equalsIgnoreCase("Yes");
            } else if (line.startsWith("Happiness: ")) {
                this.friendship = integer(value(line), this.friendship);
            } else if (line.startsWith("Poke Ball: ") || line.startsWith("Pokeball: ") || line.startsWith("Ball: ")) {
                this.pokeBall = value(line);
            } else if (line.startsWith("Gigantamax: ")) {
                this.gigantamax = value(line).equalsIgnoreCase("Yes");
            } else if (line.startsWith("Tera Type: ")) {
                this.teraType = value(line);
            } else if (line.startsWith("Dynamax Level: ")) {
                this.dynamaxLevel = integer(value(line), -1);
            } else if (line.startsWith("EVs: ")) {
                readStats(value(line), this.evs);
            } else if (line.startsWith("IVs: ")) {
                readStats(value(line), this.ivs);
            } else if (line.startsWith("- ")) {
                var move = line.substring(2).trim();
                var bracket = move.indexOf('[');
                this.moves.add(bracket > 0 ? move.substring(0, bracket).trim() : move);
            } else if (line.endsWith(" Nature")) {
                this.nature = line.substring(0, line.length() - " Nature".length()).trim();
            }
        }

        /**
         * Creates a Pokémon from the values of this set. Values that the delegate cannot find are skipped. Missing
         * EVs are 0 and missing IVs are 31. The Pokémon is healed and its moves get full PP.
         *
         * @param delegate the Pokémon delegate that finds the species, the moves and the other values
         * @param formAliases maps Showdown forme names to the mod's form names
         * @return the Pokémon, or {@code null} if the species is not found
         */
        private @Nullable UPokemon<?> create(PokemonDelegate delegate, Map<String, String> formAliases) {
            USpecies<?> species = null;
            UForm<?> form = null;
            var split = this.species.split("-");
            for (var i = split.length - 1; i > 0 && form == null; i--) {
                var speciesName = String.join("-", List.of(split).subList(0, i));
                var found = lookup(name -> delegate.hasSpecies(name) ? delegate.species(name) : null, speciesName);
                if (found != null) {
                    var foundForm = findForm(found, String.join("-", List.of(split).subList(i, split.length)), formAliases);
                    if (foundForm != null) {
                        species = found;
                        form = foundForm;
                    }
                }
            }

            if (species == null) {
                species = lookup(name -> delegate.hasSpecies(name) ? delegate.species(name) : null, this.species);
            }

            if (species == null) {
                return null;
            }

            if (form == null && this.gender != null) {
                form = species.form(this.gender);
            }

            var pokemon = species.create(this.level);
            pokemon.setLevel(this.level);

            if (this.nickname != null && !this.nickname.isBlank()) {
                pokemon.setNickname(this.nickname);
            }

            if (this.gender != null) {
                var gender = delegate.gender(this.gender);
                if (gender != null) {
                    pokemon.setGender(gender);
                }
            }

            pokemon.setShiny(this.shiny);
            pokemon.setFriendship(this.friendship);

            if (form != null) {
                pokemon.setForm(form);
            }

            if (this.item != null) {
                var item = delegate.showdownItem(this.item);
                if (!item.isEmpty()) {
                    pokemon.setHeldItem(item);
                }
            }

            if (this.ability != null) {
                var ability = lookup(delegate::ability, this.ability);
                if (ability != null) {
                    pokemon.setAbility(ability);
                }
            }

            if (this.nature != null) {
                var nature = lookup(delegate::nature, this.nature);
                if (nature != null) {
                    pokemon.setNature(nature);
                }
            }

            if (this.pokeBall != null) {
                var ball = lookup(delegate::pokeBall, this.pokeBall);
                if (ball != null) {
                    pokemon.setPokeBall(ball);
                }
            }

            if (this.gigantamax) {
                pokemon.setGigantamaxFactor(true);
            }

            if (this.teraType != null) {
                var tera = lookup(delegate::teraType, this.teraType);
                if (tera != null) {
                    pokemon.setTeraType(tera);
                }
            }

            if (this.dynamaxLevel >= 0) {
                pokemon.setDynamaxLevel(this.dynamaxLevel);
            }

            applyStats(delegate, pokemon.evs(), this.evs, 0);
            applyStats(delegate, pokemon.ivs(), this.ivs, MAX_IV);

            var moves = new ArrayList<UMoveTemplate<?>>();
            for (var name : this.moves) {
                var move = lookup(delegate::move, name);
                if (move != null) {
                    moves.add(move);
                }
            }

            if (!moves.isEmpty()) {
                var moveset = pokemon.moveset();
                for (var slot = 0; slot < Math.min(moves.size(), UMoveset.SIZE); slot++) {
                    moveset.set(slot, moves.get(slot));
                }

                for (var slot = UMoveset.SIZE - 1; slot >= moves.size(); slot--) {
                    moveset.set(slot, null);
                }

                moveset.restorePP();
            }

            pokemon.heal();

            return pokemon;
        }

        /**
         * Sets each stat in the store to its parsed value, or to the fallback if the set has no value for it.
         *
         * @param delegate the Pokémon delegate that finds the stats
         * @param store the EVs or IVs of the Pokémon
         * @param values the parsed values, keyed by the lower case Showdown stat name
         * @param fallback the value for stats that the set does not list
         */
        private static void applyStats(PokemonDelegate delegate, UStatsStore<?> store, Map<String, Integer> values, int fallback) {
            for (var i = 0; i < STATS.length; i++) {
                var stat = delegate.stat(STATS[i]);
                if (stat != null) {
                    store.set(stat, values.getOrDefault(STAT_NAMES[i].toLowerCase(Locale.ROOT), fallback));
                }
            }
        }

        /**
         * Parses stats such as {@code 252 Atk / 4 SpD} into the map.
         *
         * @param text the stats, separated by {@code /}
         * @param into the map that gets the values, keyed by the lower case stat name
         */
        private static void readStats(String text, Map<String, Integer> into) {
            for (var part : text.split("/")) {
                var pieces = part.trim().split(" ");
                if (pieces.length == 2) {
                    into.put(pieces[1].trim().toLowerCase(Locale.ROOT), integer(pieces[0], 0));
                }
            }
        }

        /**
         * Gets the text after the first {@code :} of the line.
         *
         * @param line the line
         * @return the trimmed value
         */
        private static String value(String line) {
            return line.substring(line.indexOf(':') + 1).trim();
        }

        /**
         * Parses the text as an integer.
         *
         * @param text the text to parse
         * @param fallback the value to return if the text is not an integer
         * @return the integer, or the fallback
         */
        private static int integer(String text, int fallback) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException e) {
                return fallback;
            }
        }
    }

    /**
     * Finds an item by its Showdown name in the given namespaces, such as {@code Choice Scarf} as
     * {@code cobblemon:choice_scarf}. Apostrophes are dropped, so {@code King's Rock} is {@code kings_rock}.
     */
    public static ItemStack item(String name, String... namespaces) {
        var path = name.trim().toLowerCase(Locale.ROOT).replace("é", "e").replaceAll("['’]", "").replaceAll("[^a-z0-9]+", "_");
        for (var namespace : namespaces) {
            var item = BuiltInRegistries.ITEM.getOptional(ResourceLocation.fromNamespaceAndPath(namespace, path));
            if (item.isPresent()) {
                return new ItemStack(item.get());
            }
        }
        return ItemStack.EMPTY;
    }
}
