package de.waterdu.atlantis.mod.impl.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.pokemon.parsing.UPokemonSpec;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.java.collection.UnaryMap;
import de.waterdu.atlantis.util.java.collection.UnaryPair;
import de.waterdu.atlantis.util.text.TextUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Converts Pokémon spec strings to JSON objects and back. Each spec part becomes one key, and the first part is stored
 * under {@code species}.
 */
public class PokemonSpecificationSerializer {

    private static final String SPECIES_SPEC = "species";
    private static final char QUOTE = '"';

    private PokemonSpecificationSerializer() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the string between the key and the value of a spec part in the active Pokémon mod.
     *
     * @return the spec delimiter
     */
    private static String delimiter() {
        return Mods.pokemon().specDelimiter();
    }

    /**
     * Converts the original string of a spec to a JSON object.
     *
     * @param spec the spec
     * @return the JSON object
     */
    public static JsonObject serialize(UPokemonSpec<?, ?> spec) {
        return PokemonSpecificationSerializer.serialize(spec.originalString());
    }

    /**
     * Converts the spec string of a configurable Pokémon to a JSON object.
     *
     * @param pokemon the configurable Pokémon
     * @return the JSON object
     */
    public static JsonObject serialize(ConfigurablePokemon pokemon) {
        return PokemonSpecificationSerializer.serialize(pokemon.originalSpec());
    }

    /**
     * Converts a spec string to a JSON object. If the first part is the name of a species, it is written as the ID of
     * the species, which has no spaces. Each other part is split at its first delimiter only. A part without a value
     * becomes {@code true}, or {@code false} if it starts with {@code !}. An empty spec gives an empty object. A value in
     * double quotes can have spaces, and keeps its quotes.
     *
     * @param spec the spec string, with parts separated by spaces
     * @return the JSON object
     */
    public static JsonObject serialize(String spec) {
        var trimmed = spec.trim();
        if (trimmed.isEmpty()) {
            return new JsonObject();
        }

        var split = PokemonSpecificationSerializer.split(trimmed);
        var map = UnaryMap.<String>create(split.size());
        for (var i = 0; i < split.size(); i++) {
            var pair = split.get(i).split(Pattern.quote(delimiter()), 2);
            if (i == 0 && pair.length == 1 && Mods.pokemon().hasSpecies(pair[0])) {
                map.put(SPECIES_SPEC, Mods.pokemon().species(pair[0]).id());
            } else {
                map.put(pair[0], pair.length == 1 ? "" : pair[1]);
            }
        }

        return PokemonSpecificationSerializer.serialize(map);
    }

    /**
     * Splits a spec at the spaces that are not in double quotes. A quote that is never closed is a normal character.
     *
     * @param spec the spec string
     * @return the parts, without empty ones
     */
    private static List<String> split(String spec) {
        var parts = new ArrayList<String>();
        var part = new StringBuilder();
        var quoted = false;
        for (var i = 0; i < spec.length(); i++) {
            var character = spec.charAt(i);
            if (character == QUOTE) {
                quoted = !quoted && spec.indexOf(QUOTE, i + 1) >= 0;
            }

            if (character != ' ' || quoted) {
                part.append(character);
            } else if (!part.isEmpty()) {
                parts.add(part.toString());
                part.setLength(0);
            }
        }

        if (!part.isEmpty()) {
            parts.add(part.toString());
        }

        return parts;
    }

    /**
     * Converts a map of spec keys and values to a JSON object. Values become booleans, numbers or strings.
     *
     * @param specs the spec keys mapped to their values. An empty value is a boolean flag.
     * @return the JSON object
     */
    public static JsonObject serialize(UnaryMap<String> specs) {
        var object = new JsonObject();
        for (var pair : specs.pairs()) {
            SpecValue.parse(pair).addToJsonObject(object);
        }
        return object;
    }

    /**
     * Converts a JSON object back to a spec string, in the order of its keys. Before 10.0.0, a quoted value with spaces was
     * cut at its first space, and the other words became flags of their own. Such words are joined with the value again.
     *
     * @param object the JSON object
     * @return the configurable Pokémon of the spec string
     */
    public static ConfigurablePokemon deserialize(JsonObject object) {
        var builder = new StringBuilder();
        var entries = List.copyOf(object.asMap().entrySet());
        var open = 0;
        for (var i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            if (!builder.isEmpty()) {
                builder.append(" ");
            }

            if (open > 0) {
                builder.append(entry.getKey());
                open--;
                continue;
            }

            builder.append(SpecValue.parse(entry.getKey(), entry.getValue()).toFullSpec());
            open = PokemonSpecificationSerializer.cutWords(entries, i);
        }
        return ConfigurablePokemon.of(builder.toString());
    }

    /**
     * Counts the flags after a value that are the rest of it. The value starts with a quote and has no other, and the last
     * of the flags ends with one.
     *
     * @param entries the entries of the JSON object
     * @param index the index of the value
     * @return the number of flags, or {@code 0} if the value is complete
     */
    private static int cutWords(List<Map.Entry<String, JsonElement>> entries, int index) {
        var value = entries.get(index).getValue().getAsString();
        if (value.isEmpty() || value.charAt(0) != QUOTE || value.indexOf(QUOTE, 1) >= 0) {
            return 0;
        }

        for (var i = index + 1; i < entries.size() && entries.get(i).getValue().getAsString().equals("true"); i++) {
            var word = entries.get(i).getKey();
            if (word.indexOf(QUOTE) >= 0) {
                return word.indexOf(QUOTE) == word.length() - 1 ? i - index : 0;
            }
        }

        return 0;
    }

    /**
     * Holds the key and the typed value of one spec part.
     *
     * @param <T> the type of the value
     */
    private static class SpecValue<T> {

        private final String spec;
        private final T value;

        private final boolean isBoolean;
        private final boolean isNumber;
        private final boolean isString;

        /**
         * Creates a spec value and records whether the value is a boolean, a number or a string.
         *
         * @param spec the key of the spec part
         * @param value the value of the spec part
         */
        private SpecValue(String spec, T value) {
            this.spec = spec;
            this.value = value;
            this.isBoolean = value instanceof Boolean;
            this.isNumber = value instanceof Number;
            this.isString = value instanceof String;
        }

        /**
         * Parses a key and value pair from a spec string. An empty value becomes {@code true}, or {@code false} with
         * the {@code !} removed from the key if the key starts with {@code !}.
         *
         * @param spec the key and the value
         * @return the spec value
         */
        public static SpecValue<?> parse(UnaryPair<String> spec) {
            if (spec.getB().isEmpty()) {
                if (spec.getA().startsWith("!")) {
                    return new SpecValue<>(spec.getA().substring(1), false);
                } else {
                    return new SpecValue<>(spec.getA(), true);
                }
            } else if (TextUtils.isNumberParsable(spec.getB())) {
                return new SpecValue<>(spec.getA(), SpecValue.number(spec.getB()));
            } else {
                return new SpecValue<>(spec.getA(), spec.getB());
            }
        }

        /**
         * Parses a key and a JSON value. The value becomes a boolean, a number or a string.
         *
         * @param spec the key
         * @param element the JSON value, read as a string
         * @return the spec value
         */
        public static SpecValue<?> parse(String spec, JsonElement element) {
            var value = element.getAsString();
            if (value.equals("true") || value.equals("false")) {
                return new SpecValue<>(spec, Boolean.parseBoolean(value));
            } else if (TextUtils.isNumberParsable(value)) {
                return new SpecValue<>(spec, SpecValue.number(value));
            } else {
                return new SpecValue<>(spec, value);
            }
        }

        /**
         * Parses a number as a {@link Long}, or as a {@link Double} if it is not a whole number.
         *
         * @param value the text to parse
         * @return the number
         */
        private static Number number(String value) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException e) {
                return Double.parseDouble(value);
            }
        }

        /**
         * Converts this value to a spec part.
         *
         * @return only the value for the {@code species} key, otherwise the key, the delimiter and the value
         */
        public String toFullSpec() {
            if (SPECIES_SPEC.equalsIgnoreCase(this.spec)) {
                return this.value.toString();
            }
            return this.spec + delimiter() + this.value.toString();
        }

        /**
         * Converts the value to a JSON primitive.
         *
         * @return the JSON primitive, or an empty string if the value is not a boolean, a number or a string
         */
        public JsonPrimitive toJson() {
            if (this.isBoolean) {
                return new JsonPrimitive((Boolean) this.value);
            } else if (this.isNumber) {
                return new JsonPrimitive((Number) this.value);
            } else if (this.isString) {
                return new JsonPrimitive((String) this.value);
            } else {
                return new JsonPrimitive("");
            }
        }

        /**
         * Adds this value to the object under its key.
         *
         * @param object the JSON object to add to
         */
        public void addToJsonObject(JsonObject object) {
            object.add(this.spec, this.toJson());
        }
    }
}
