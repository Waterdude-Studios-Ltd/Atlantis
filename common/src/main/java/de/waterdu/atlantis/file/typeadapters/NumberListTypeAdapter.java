package de.waterdu.atlantis.file.typeadapters;

import com.google.common.collect.Sets;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import com.google.gson.reflect.TypeToken;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.java.JsonUtils;
import de.waterdu.atlantis.util.java.collection.CompactJsonArrayList;

import java.lang.reflect.Type;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Serializes a list of numbers. A {@link CompactJsonArrayList} is written as one string such as {@code "1-3,5"},
 * where ranges are used only for whole-number types. Other lists are written as JSON arrays.
 *
 * @param <T> the number type
 */
public class NumberListTypeAdapter<T extends Number> implements JsonSerializer<List<T>>, JsonDeserializer<List<T>> {

    protected static final Set<Class<?>> CARDINALS = Sets.newHashSet(
            Integer.class, Short.class, Byte.class, Long.class, BigInteger.class, AtomicInteger.class, AtomicLong.class
    );

    public static final NumberListTypeAdapter<Integer> INTEGER = new NumberListTypeAdapter<>(Integer.class, Integer::parseInt, Long::intValue, String::valueOf);
    public static final NumberListTypeAdapter<Long> LONG = new NumberListTypeAdapter<>(Long.class, Long::parseLong, ___ -> ___, String::valueOf);
    public static final NumberListTypeAdapter<Short> SHORT = new NumberListTypeAdapter<>(Short.class, Short::parseShort, Long::shortValue, String::valueOf);
    public static final NumberListTypeAdapter<Byte> BYTE = new NumberListTypeAdapter<>(Byte.class, Byte::parseByte, Long::byteValue, String::valueOf);
    public static final NumberListTypeAdapter<BigInteger> BIG_INTEGER = new NumberListTypeAdapter<>(BigInteger.class, s -> BigInteger.valueOf(Long.parseLong(s)), BigInteger::valueOf, String::valueOf);
    public static final NumberListTypeAdapter<AtomicInteger> ATOMIC_INTEGER = new NumberListTypeAdapter<>(AtomicInteger.class, s -> new AtomicInteger(Integer.parseInt(s)), l -> new AtomicInteger(l.intValue()), a -> String.valueOf(a.get()));
    public static final NumberListTypeAdapter<AtomicLong> ATOMIC_LONG = new NumberListTypeAdapter<>(AtomicLong.class, s -> new AtomicLong(Long.parseLong(s)), AtomicLong::new, a -> String.valueOf(a.get()));

    private static final Pattern RANGE = Pattern.compile("(-?\\d+)\\s*-\\s*(-?\\d+)");

    public static final List<NumberListTypeAdapter<?>> ADAPTERS = List.of(INTEGER, LONG, SHORT, BYTE, BIG_INTEGER, ATOMIC_INTEGER, ATOMIC_LONG);

    private final Class<T> type;
    private final Function<String, T> decoder;
    private final Function<Long, T> converter;
    private final Function<T, String> encoder;

    private final boolean cardinal;
    private final TypeToken<?> typeToken;

    /**
     * Creates an adapter for lists of the number type.
     *
     * @param type the number type
     * @param decoder parses one number from a string
     * @param converter converts a {@code long} in a range to the number type
     * @param encoder writes one number as a string
     */
    public NumberListTypeAdapter(
            Class<T> type, Function<String, T> decoder, Function<Long, T> converter, Function<T, String> encoder
    ) {
        this.type = type;
        this.decoder = decoder;
        this.converter = converter;
        this.encoder = encoder;
        this.cardinal = NumberListTypeAdapter.CARDINALS.contains(type);
        this.typeToken = TypeToken.getParameterized(List.class, type);
    }

    /**
     * @return the type token of the {@code List<T>} type that this adapter handles
     */
    public TypeToken<?> typeToken() {
        return this.typeToken;
    }

    /**
     * @return the {@code List<T>} type that this adapter handles
     */
    public Type type() {
        return this.typeToken().getType();
    }

    /**
     * Reads a JSON array, or a comma-separated string with ranges such as {@code 1-3} or {@code -5--3} for
     * whole-number types. A value with a minus sign in front, such as {@code -5}, is one number. Values that fail to
     * parse are skipped and logged, because the next save removes them from the file.
     *
     * @param json the JSON array or string
     * @param typeOfT the type to read
     * @param context the deserialization context
     * @return the list, which is empty if the element is neither an array nor a primitive
     */
    @Override
    public List<T> deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
        if (json.isJsonArray()) {
            return JsonUtils.deserializeList(json.getAsJsonArray(), element -> context.deserialize(element, this.type));
        } else if (json.isJsonPrimitive()) {
            var value = json.getAsString();
            var array = value.split(",");
            var values = new CompactJsonArrayList<T>(array.length);
            for (var s : array) {
                var token = s.trim();
                try {
                    var range = this.cardinal ? RANGE.matcher(token) : null;
                    if (range != null && range.matches()) {
                        var end = this.decoder.apply(range.group(2)).longValue();
                        for (var i = this.decoder.apply(range.group(1)).longValue(); i <= end; i++) {
                            values.add(this.converter.apply(i));
                        }
                    } else {
                        values.add(this.decoder.apply(token));
                    }
                } catch (Exception e) {
                    if (!token.isEmpty()) {
                        AtlantisLogger.warn("Skipped \"{}\" in the list of numbers \"{}\", because it is not valid. The next save removes it from the file.", token, value);
                    }
                }
            }
            return values;
        } else {
            return new ArrayList<>();
        }
    }

    /**
     * Sorts a {@link CompactJsonArrayList} and writes it as one comma-separated string, with consecutive whole
     * numbers joined into ranges. Writes other lists as JSON arrays.
     *
     * @param src the list to write
     * @param typeOfSrc the type to write
     * @param context the serialization context
     * @return the JSON string or array
     */
    @Override
    public JsonElement serialize(List<T> src, Type typeOfSrc, JsonSerializationContext context) {
        if (src instanceof CompactJsonArrayList) {
            src.sort(Comparator.comparingLong(Number::longValue));
            var builder = new StringBuilder();
            var check = 0L;
            var range = false;
            for (var i : src) {
                if (builder.isEmpty()) {
                    check = i.longValue();
                    builder.append(this.encoder.apply(i));
                } else {
                    if (this.cardinal && i.longValue() == check + 1) {
                        range = true;
                        check = i.longValue();
                    } else {
                        if (range) {
                            builder.append("-").append(check);
                            range = false;
                        }

                        builder.append(",").append(this.encoder.apply(i));
                        check = i.longValue();
                    }
                }
            }

            if (range) {
                builder.append("-").append(check);
            }

            return new JsonPrimitive(builder.toString());
        } else {
            return JsonUtils.serializeList(src, JsonPrimitive::new);
        }
    }
}
