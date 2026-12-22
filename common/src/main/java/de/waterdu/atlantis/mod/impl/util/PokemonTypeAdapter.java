package de.waterdu.atlantis.mod.impl.util;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;

import java.lang.reflect.Type;

/**
 * Reads and writes a {@link UPokemon} as JSON through the Pokémon delegate.
 */
public class PokemonTypeAdapter implements JsonDeserializer<UPokemon<?>>, JsonSerializer<UPokemon<?>> {

    /**
     * What an admin must do about a Pokémon that cannot be read. It is part of the error in the log. The read of a file ends
     * at the first such Pokémon.
     */
    public static final String REPAIR = "Bring back what is missing, such as the data pack of its species or the old limits in the config of the Pokémon mod, "
            + "or remove the Pokémon from the data, then reload or restart. The error names only the first such Pokémon of the data";

    /**
     * Reads a Pokémon from JSON with the Pokémon delegate. Data that the mod cannot read makes the read of the whole file
     * fail, so that the file keeps the Pokémon. A placeholder would replace it at the next save.
     *
     * @param json the JSON of the Pokémon
     * @param typeOfT the type to read
     * @param context the deserialization context
     * @return the Pokémon
     * @throws JsonParseException if the mod cannot read the Pokémon
     */
    @Override
    public UPokemon<?> deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
        try {
            return Mods.pokemon().parsePokemon(json);
        } catch (IllegalArgumentException e) {
            throw new JsonParseException("A Pokémon cannot be read: " + e.getMessage() + ". " + REPAIR + ". The Pokémon is " + json, e);
        }
    }

    /**
     * Writes the Pokémon as JSON with {@link UPokemon#toJson()}.
     *
     * @param src the Pokémon
     * @param typeOfSrc the type to write
     * @param context the serialization context
     * @return the JSON of the Pokémon
     */
    @Override
    public JsonElement serialize(UPokemon<?> src, Type typeOfSrc, JsonSerializationContext context) {
        return src.toJson();
    }
}