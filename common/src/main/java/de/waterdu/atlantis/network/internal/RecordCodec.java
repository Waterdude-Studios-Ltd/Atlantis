package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.trident.TineContext;
import de.waterdu.atlantis.util.text.Text;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Encodes a record from its components, or a single value of a supported type. The supported types are
 * {@code boolean}, {@code byte}, {@code short}, {@code int}, {@code long}, {@code float}, {@code double} and their
 * boxes, {@link String}, enums, {@link UUID}, {@link Text}, {@link ItemStack}, {@link ResourceLocation},
 * {@link BlockPos}, records, and {@link Optional}, {@link List}, {@link Set} and {@link Map} of these.
 * <p>
 * The wire form of each type:
 * <ul>
 *     <li>{@code boolean}: one byte. {@code byte}: one byte. {@code short}: two bytes. {@code int} and {@code long}:
 *     a VarInt and a VarLong. {@code float} and {@code double}: four and eight bytes.</li>
 *     <li>{@link String}: a VarInt byte length and the UTF-8 bytes, at most {@link #MAX_STRING_LENGTH}
 *     characters.</li>
 *     <li>An enum: the ordinal as a VarInt.</li>
 *     <li>{@link UUID}, {@link ResourceLocation} and {@link BlockPos}: their vanilla stream codecs.</li>
 *     <li>{@link Text}: the compiled component, with {@link ComponentSerialization#STREAM_CODEC}. It decodes to a
 *     {@link Text.Compiled}.</li>
 *     <li>{@link ItemStack}: {@link ItemStack#OPTIONAL_STREAM_CODEC}, so the empty stack is allowed.</li>
 *     <li>A record: its components in declaration order.</li>
 *     <li>{@link Optional}: a boolean, then the value if it is present.</li>
 *     <li>{@link List}, {@link Set} and {@link Map}: a VarInt length, then the elements, or each key followed by its
 *     value, in encounter order. They decode to unmodifiable collections that keep that order.</li>
 * </ul>
 * A {@code null} value is refused at encode. The codec of each record class is cached until the teardown of the
 * Tine that owns the class.
 *
 * @param <T> the type of the value
 */
@NullMarked
public final class RecordCodec<T> {

    /**
     * The most characters that a string can have.
     */
    public static final int MAX_STRING_LENGTH = 8_388_608;

    /**
     * The most levels of records and collections that a value can nest.
     */
    public static final int MAX_DEPTH = 256;

    /**
     * The most elements that a collection can have when its elements can take no bytes, such as records without
     * components.
     */
    private static final int MAX_EMPTY_ELEMENTS = 1_048_576;

    private static final String SUPPORTED = "A message can hold boolean, the number types and their boxes, String, "
        + "enums, UUID, Text, ItemStack, ResourceLocation, BlockPos, records, and Optional, List, Set and Map of these.";

    private static final Map<Class<?>, Leaf> LEAVES = leaves();

    private static final Map<Class<?>, RecordCodec<?>> CACHE = new ConcurrentHashMap<>();

    private final Type type;
    private final ValueCodec codec;

    /**
     * Creates a codec.
     *
     * @param type the type of the value
     * @param codec the codec of the value
     */
    private RecordCodec(Type type, ValueCodec codec) {
        this.type = type;
        this.codec = codec;
    }

    /**
     * Gives the codec of a record class. The codec is built once and cached. The cache entry goes at the teardown of
     * the Tine that owns the class. A class that no Tine owns stays cached.
     *
     * @param type the record class
     * @param <T> the record type
     * @return the codec
     * @throws IllegalArgumentException if a component has a type that is not supported, or Atlantis cannot reach
     *     the record
     */
    @SuppressWarnings("unchecked")
    public static <T extends Record> RecordCodec<T> of(Class<T> type) {
        return (RecordCodec<T>) cached(type);
    }

    /**
     * Gives the codec of a single value of a supported type, such as the reply of a request.
     *
     * @param type the type of the value, which can be generic, such as {@code List<String>}
     * @return the codec
     * @throws IllegalArgumentException if the type is not supported
     */
    public static RecordCodec<?> ofValue(Type type) {
        if (type instanceof Class<?> clazz && clazz.isRecord()) {
            return cached(clazz);
        }

        requireSupported(type);
        return new RecordCodec<>(type, build(type, "the value"));
    }

    /**
     * Gives the codec of a single value of a supported class.
     *
     * @param type the class of the value
     * @param <T> the type of the value
     * @return the codec
     * @throws IllegalArgumentException if the class is not supported
     */
    @SuppressWarnings("unchecked")
    public static <T> RecordCodec<T> ofValue(Class<T> type) {
        return (RecordCodec<T>) ofValue((Type) type);
    }

    /**
     * Checks that a codec can encode the type. For a record, it checks each component, and the components of nested
     * records.
     *
     * @param type the type to check
     * @throws IllegalArgumentException if the type is not supported. The message names the record, the component
     *     and the type.
     */
    public static void requireSupported(Type type) {
        check(type, type, "The value", new HashSet<>());
    }

    /**
     * @param clazz a class
     * @return the name of the class in a schema if it is a leaf type, such as {@code int} for {@link Integer}, or
     *     {@code null} if it is not
     */
    static @Nullable String leafName(Class<?> clazz) {
        var leaf = LEAVES.get(clazz);
        return leaf == null ? null : leaf.name();
    }

    /**
     * @return the type of the value
     */
    public Type type() {
        return this.type;
    }

    /**
     * Writes the value to the buffer.
     *
     * @param buffer the buffer to write to
     * @param value the value to write
     * @throws IllegalArgumentException if the value or a part of it is {@code null}, or it nests deeper than
     *     {@link #MAX_DEPTH}
     */
    public void encode(RegistryFriendlyByteBuf buffer, T value) {
        encodeNonNull(this.codec, buffer, value, "The value", 0);
    }

    /**
     * Reads a value from the buffer.
     *
     * @param buffer the buffer to read from
     * @return the value
     * @throws DecoderException if the bytes do not hold a valid value
     */
    @SuppressWarnings("unchecked")
    public T decode(RegistryFriendlyByteBuf buffer) {
        try {
            return (T) this.codec.decode(buffer, 0);
        } catch (DecoderException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DecoderException("Cannot decode " + this.type.getTypeName() + ": " + e.getMessage(), e);
        }
    }

    /**
     * Gives the cached codec of a record class, and builds it if there is none.
     *
     * @param type the record class
     * @return the codec
     */
    private static RecordCodec<?> cached(Class<?> type) {
        var codec = CACHE.get(type);
        if (codec != null) {
            return codec;
        }

        if (!type.isRecord()) {
            throw new IllegalArgumentException(type.getName() + " is not a record.");
        }

        requireSupported(type);
        var created = new RecordCodec<>(type, new RecordValueCodec(type));
        var existing = CACHE.putIfAbsent(type, created);
        if (existing != null) {
            return existing;
        }

        TineContext.recordForOwnerOf(type, () -> CACHE.remove(type, created));
        return created;
    }

    /**
     * Checks a type and the types it holds.
     *
     * @param type the type to check
     * @param whole the type of the component or value that holds the type
     * @param where the component or value that holds the type, for the message
     * @param checked the records that are already checked
     * @throws IllegalArgumentException if the type is not supported
     */
    private static void check(Type type, Type whole, String where, Set<Class<?>> checked) {
        if (type instanceof Class<?> clazz) {
            if (LEAVES.containsKey(clazz) || clazz.isEnum()) {
                return;
            }

            if (clazz.isRecord()) {
                if (checked.add(clazz)) {
                    for (var component : clazz.getRecordComponents()) {
                        var componentType = component.getGenericType();
                        check(componentType, componentType, "Component " + component.getName() + " of record " + clazz.getName(), checked);
                    }
                }

                return;
            }
        }

        if (type instanceof ParameterizedType parameterized && parameterized.getRawType() instanceof Class<?> raw) {
            if (raw == Optional.class || raw == List.class || raw == Set.class || raw == Map.class) {
                for (var argument : parameterized.getActualTypeArguments()) {
                    check(argument, whole, where, checked);
                }

                return;
            }
        }

        var in = type.equals(whole) ? "" : " in " + whole.getTypeName();
        throw new IllegalArgumentException(where + " has the unsupported type " + type.getTypeName() + in + ". " + SUPPORTED);
    }

    /**
     * Builds the codec of a type that {@link #requireSupported(Type)} accepted.
     *
     * @param type the type
     * @param where the component or value of the type, for messages
     * @return the codec
     */
    private static ValueCodec build(Type type, String where) {
        if (type instanceof ParameterizedType parameterized) {
            var raw = parameterized.getRawType();
            var arguments = parameterized.getActualTypeArguments();
            if (raw == Optional.class) {
                return new OptionalCodec(build(arguments[0], "the value of " + where), "the value of " + where);
            }

            if (raw == List.class) {
                return new ListCodec(build(arguments[0], "an element of " + where), "an element of " + where);
            }

            if (raw == Set.class) {
                return new SetCodec(build(arguments[0], "an element of " + where), "an element of " + where);
            }

            return new MapCodec(build(arguments[0], "a key of " + where), build(arguments[1], "a value of " + where), where);
        }

        var clazz = (Class<?>) type;
        var leaf = LEAVES.get(clazz);
        if (leaf != null) {
            return new LeafCodec(leaf);
        }

        if (clazz.isEnum()) {
            return new EnumCodec(clazz);
        }

        return new NestedRecordCodec(clazz);
    }

    /**
     * Writes a value that must not be {@code null}.
     *
     * @param codec the codec of the value
     * @param buffer the buffer to write to
     * @param value the value
     * @param where the component or value, for the message
     * @param depth the nesting depth of the value
     * @throws IllegalArgumentException if the value is {@code null}
     */
    private static void encodeNonNull(ValueCodec codec, RegistryFriendlyByteBuf buffer, @Nullable Object value, String where, int depth) {
        if (value == null) {
            throw new IllegalArgumentException(capitalize(where) + " is null. Use Optional for a value that can be absent.");
        }
        codec.encode(buffer, value, depth);
    }

    /**
     * Reads the length of a collection and checks that the bytes left can hold it.
     *
     * @param buffer the buffer to read from
     * @param minimumElementSize the fewest bytes that an element takes
     * @param where the elements, for the message
     * @return the length
     * @throws DecoderException if the length is negative or too high
     */
    private static int readLength(RegistryFriendlyByteBuf buffer, int minimumElementSize, String where) {
        var length = VarInt.read(buffer);
        var limit = minimumElementSize > 0 ? buffer.readableBytes() / minimumElementSize : MAX_EMPTY_ELEMENTS;
        if (length < 0 || length > limit) {
            throw new DecoderException("The length " + length + " of " + where + " is not possible.");
        }
        return length;
    }

    /**
     * @param depth the nesting depth to check
     * @return the depth of the next level
     * @throws IllegalArgumentException if the depth is more than {@link #MAX_DEPTH}
     */
    private static int deeperForEncode(int depth) {
        if (depth >= MAX_DEPTH) {
            throw new IllegalArgumentException("The value nests deeper than " + MAX_DEPTH + " levels.");
        }
        return depth + 1;
    }

    /**
     * @param depth the nesting depth to check
     * @return the depth of the next level
     * @throws DecoderException if the depth is more than {@link #MAX_DEPTH}
     */
    private static int deeperForDecode(int depth) {
        if (depth >= MAX_DEPTH) {
            throw new DecoderException("The value nests deeper than " + MAX_DEPTH + " levels.");
        }
        return depth + 1;
    }

    /**
     * @param text a text
     * @return the text with its first character in uppercase
     */
    private static String capitalize(String text) {
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /**
     * @param throwable the exception of a method handle call
     * @return a runtime exception to throw
     */
    private static RuntimeException unchecked(Throwable throwable) {
        if (throwable instanceof RuntimeException runtime) {
            return runtime;
        }

        if (throwable instanceof Error error) {
            throw error;
        }

        return new IllegalStateException(throwable);
    }

    /**
     * @return the codecs of the leaf types, by class
     */
    private static Map<Class<?>, Leaf> leaves() {
        var map = new LinkedHashMap<Class<?>, Leaf>();
        putBoth(map, boolean.class, Boolean.class, new Leaf("boolean", ByteBufCodecs.BOOL, 1));
        putBoth(map, byte.class, Byte.class, new Leaf("byte", ByteBufCodecs.BYTE, 1));
        putBoth(map, short.class, Short.class, new Leaf("short", ByteBufCodecs.SHORT, 2));
        putBoth(map, int.class, Integer.class, new Leaf("int", ByteBufCodecs.VAR_INT, 1));
        putBoth(map, long.class, Long.class, new Leaf("long", ByteBufCodecs.VAR_LONG, 1));
        putBoth(map, float.class, Float.class, new Leaf("float", ByteBufCodecs.FLOAT, 4));
        putBoth(map, double.class, Double.class, new Leaf("double", ByteBufCodecs.DOUBLE, 8));
        map.put(String.class, new Leaf("String", ByteBufCodecs.stringUtf8(MAX_STRING_LENGTH), 1));
        map.put(UUID.class, new Leaf("UUID", UUIDUtil.STREAM_CODEC, 16));
        map.put(Text.class, new Leaf("Text", ComponentSerialization.STREAM_CODEC.<Text>map(Text.Compiled::of, text -> text.compile(false)), 1));
        map.put(ItemStack.class, new Leaf("ItemStack", ItemStack.OPTIONAL_STREAM_CODEC, 1));
        map.put(ResourceLocation.class, new Leaf("ResourceLocation", ResourceLocation.STREAM_CODEC, 1));
        map.put(BlockPos.class, new Leaf("BlockPos", BlockPos.STREAM_CODEC, 8));
        return Collections.unmodifiableMap(map);
    }

    /**
     * Puts the leaf for a primitive and for its box.
     *
     * @param map the map to put into
     * @param primitive the primitive class
     * @param box the box class
     * @param leaf the leaf of both
     */
    private static void putBoth(Map<Class<?>, Leaf> map, Class<?> primitive, Class<?> box, Leaf leaf) {
        map.put(primitive, leaf);
        map.put(box, leaf);
    }

    /**
     * Encodes and decodes one part of a value.
     */
    private interface ValueCodec {

        /**
         * Writes a value that is not {@code null}.
         *
         * @param buffer the buffer to write to
         * @param value the value
         * @param depth the nesting depth of the value
         */
        void encode(RegistryFriendlyByteBuf buffer, Object value, int depth);

        /**
         * Reads a value.
         *
         * @param buffer the buffer to read from
         * @param depth the nesting depth of the value
         * @return the value
         */
        Object decode(RegistryFriendlyByteBuf buffer, int depth);

        /**
         * @return the fewest bytes that a value takes, or {@code 0} if it is not known
         */
        int minimumSize();
    }

    /**
     * A type with a vanilla stream codec.
     *
     * @param name the name of the type in a schema
     * @param codec the stream codec
     * @param minimumSize the fewest bytes that a value takes
     */
    private record Leaf(String name, StreamCodec<? super RegistryFriendlyByteBuf, ?> codec, int minimumSize) {
    }

    /**
     * Encodes a leaf type with its stream codec.
     *
     * @param leaf the leaf type
     */
    private record LeafCodec(Leaf leaf) implements ValueCodec {

        /**
         * Writes the value with the stream codec.
         *
         * @param buffer the buffer to write to
         * @param value the value
         * @param depth the nesting depth of the value
         */
        @Override
        @SuppressWarnings("unchecked")
        public void encode(RegistryFriendlyByteBuf buffer, Object value, int depth) {
            ((StreamCodec<RegistryFriendlyByteBuf, Object>) this.leaf.codec()).encode(buffer, value);
        }

        /**
         * Reads the value with the stream codec.
         *
         * @param buffer the buffer to read from
         * @param depth the nesting depth of the value
         * @return the value
         */
        @Override
        @SuppressWarnings("unchecked")
        public Object decode(RegistryFriendlyByteBuf buffer, int depth) {
            return ((StreamCodec<RegistryFriendlyByteBuf, Object>) this.leaf.codec()).decode(buffer);
        }

        /**
         * @return the fewest bytes that a value of the leaf type takes
         */
        @Override
        public int minimumSize() {
            return this.leaf.minimumSize();
        }
    }

    /**
     * Encodes an enum constant as its ordinal.
     *
     * @param type the enum class
     */
    private record EnumCodec(Class<?> type) implements ValueCodec {

        /**
         * Writes the ordinal of the constant.
         *
         * @param buffer the buffer to write to
         * @param value the enum constant
         * @param depth the nesting depth of the value
         */
        @Override
        public void encode(RegistryFriendlyByteBuf buffer, Object value, int depth) {
            VarInt.write(buffer, ((Enum<?>) value).ordinal());
        }

        /**
         * Reads an ordinal and gives its constant.
         *
         * @param buffer the buffer to read from
         * @param depth the nesting depth of the value
         * @return the enum constant
         * @throws DecoderException if the enum has no constant with the ordinal
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, int depth) {
            var constants = this.type.getEnumConstants();
            var ordinal = VarInt.read(buffer);
            if (ordinal < 0 || ordinal >= constants.length) {
                throw new DecoderException(this.type.getName() + " has no constant with the ordinal " + ordinal + ".");
            }
            return constants[ordinal];
        }

        /**
         * @return one byte, the smallest VarInt
         */
        @Override
        public int minimumSize() {
            return 1;
        }
    }

    /**
     * Encodes a record inside another value with the cached codec of its class.
     *
     * @param type the record class
     */
    private record NestedRecordCodec(Class<?> type) implements ValueCodec {

        /**
         * Writes the record.
         *
         * @param buffer the buffer to write to
         * @param value the record
         * @param depth the nesting depth of the value
         */
        @Override
        public void encode(RegistryFriendlyByteBuf buffer, Object value, int depth) {
            cached(this.type).codec.encode(buffer, value, deeperForEncode(depth));
        }

        /**
         * Reads the record.
         *
         * @param buffer the buffer to read from
         * @param depth the nesting depth of the value
         * @return the record
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, int depth) {
            return cached(this.type).codec.decode(buffer, deeperForDecode(depth));
        }

        /**
         * @return {@code 0}, because the size is not computed for nested records
         */
        @Override
        public int minimumSize() {
            return 0;
        }
    }

    /**
     * Encodes an {@link Optional} as a boolean and the value if it is present.
     *
     * @param value the codec of the value
     * @param where the value, for messages
     */
    private record OptionalCodec(ValueCodec value, String where) implements ValueCodec {

        /**
         * Writes whether the value is present, then the value.
         *
         * @param buffer the buffer to write to
         * @param value the optional
         * @param depth the nesting depth of the value
         */
        @Override
        public void encode(RegistryFriendlyByteBuf buffer, Object value, int depth) {
            var optional = (Optional<?>) value;
            buffer.writeBoolean(optional.isPresent());
            if (optional.isPresent()) {
                this.value.encode(buffer, optional.get(), deeperForEncode(depth));
            }
        }

        /**
         * Reads whether the value is present, then the value.
         *
         * @param buffer the buffer to read from
         * @param depth the nesting depth of the value
         * @return the optional
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, int depth) {
            if (!buffer.readBoolean()) {
                return Optional.empty();
            }
            return Optional.of(this.value.decode(buffer, deeperForDecode(depth)));
        }

        /**
         * @return one byte, for the boolean
         */
        @Override
        public int minimumSize() {
            return 1;
        }
    }

    /**
     * Encodes a {@link List} as a length and the elements.
     *
     * @param element the codec of the elements
     * @param where the elements, for messages
     */
    private record ListCodec(ValueCodec element, String where) implements ValueCodec {

        /**
         * Writes the length and each element.
         *
         * @param buffer the buffer to write to
         * @param value the list
         * @param depth the nesting depth of the value
         */
        @Override
        public void encode(RegistryFriendlyByteBuf buffer, Object value, int depth) {
            var list = (List<?>) value;
            var next = deeperForEncode(depth);
            VarInt.write(buffer, list.size());
            for (var element : list) {
                encodeNonNull(this.element, buffer, element, this.where, next);
            }
        }

        /**
         * Reads the length and each element.
         *
         * @param buffer the buffer to read from
         * @param depth the nesting depth of the value
         * @return an unmodifiable list
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, int depth) {
            var next = deeperForDecode(depth);
            var length = readLength(buffer, this.element.minimumSize(), this.where);
            var list = new ArrayList<>(Math.min(length, 256));
            for (var i = 0; i < length; i++) {
                list.add(this.element.decode(buffer, next));
            }

            return Collections.unmodifiableList(list);
        }

        /**
         * @return one byte, the smallest length
         */
        @Override
        public int minimumSize() {
            return 1;
        }
    }

    /**
     * Encodes a {@link Set} as a length and the elements, in encounter order.
     *
     * @param element the codec of the elements
     * @param where the elements, for messages
     */
    private record SetCodec(ValueCodec element, String where) implements ValueCodec {

        /**
         * Writes the length and each element.
         *
         * @param buffer the buffer to write to
         * @param value the set
         * @param depth the nesting depth of the value
         */
        @Override
        public void encode(RegistryFriendlyByteBuf buffer, Object value, int depth) {
            var set = (Set<?>) value;
            var next = deeperForEncode(depth);
            VarInt.write(buffer, set.size());
            for (var element : set) {
                encodeNonNull(this.element, buffer, element, this.where, next);
            }
        }

        /**
         * Reads the length and each element.
         *
         * @param buffer the buffer to read from
         * @param depth the nesting depth of the value
         * @return an unmodifiable set that keeps the order of the elements
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, int depth) {
            var next = deeperForDecode(depth);
            var length = readLength(buffer, this.element.minimumSize(), this.where);
            var set = new LinkedHashSet<>(Math.min(length, 256));
            for (var i = 0; i < length; i++) {
                set.add(this.element.decode(buffer, next));
            }

            return Collections.unmodifiableSet(set);
        }

        /**
         * @return one byte, the smallest length
         */
        @Override
        public int minimumSize() {
            return 1;
        }
    }

    /**
     * Encodes a {@link Map} as a length and each key followed by its value, in encounter order.
     *
     * @param key the codec of the keys
     * @param value the codec of the values
     * @param where the map, for messages
     */
    private record MapCodec(ValueCodec key, ValueCodec value, String where) implements ValueCodec {

        /**
         * Writes the length and each entry.
         *
         * @param buffer the buffer to write to
         * @param value the map
         * @param depth the nesting depth of the value
         */
        @Override
        public void encode(RegistryFriendlyByteBuf buffer, Object value, int depth) {
            var map = (Map<?, ?>) value;
            var next = deeperForEncode(depth);
            VarInt.write(buffer, map.size());
            for (var entry : map.entrySet()) {
                encodeNonNull(this.key, buffer, entry.getKey(), "a key of " + this.where, next);
                encodeNonNull(this.value, buffer, entry.getValue(), "a value of " + this.where, next);
            }
        }

        /**
         * Reads the length and each entry.
         *
         * @param buffer the buffer to read from
         * @param depth the nesting depth of the value
         * @return an unmodifiable map that keeps the order of the entries
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, int depth) {
            var next = deeperForDecode(depth);
            var length = readLength(buffer, this.key.minimumSize() + this.value.minimumSize(), "the entries of " + this.where);
            var map = new LinkedHashMap<>(Math.min(length, 256));
            for (var i = 0; i < length; i++) {
                var key = this.key.decode(buffer, next);
                map.put(key, this.value.decode(buffer, next));
            }

            return Collections.unmodifiableMap(map);
        }

        /**
         * @return one byte, the smallest length
         */
        @Override
        public int minimumSize() {
            return 1;
        }
    }

    /**
     * Encodes a record as its components in declaration order, and decodes it through its canonical constructor.
     */
    private static final class RecordValueCodec implements ValueCodec {

        private final Class<?> type;
        private final List<Part> parts;
        private final MethodHandle constructor;

        /**
         * Builds the codec of each component and finds the canonical constructor.
         *
         * @param type the record class, which {@link #requireSupported(Type)} accepted
         * @throws IllegalArgumentException if Atlantis cannot reach the accessors or the constructor
         */
        RecordValueCodec(Class<?> type) {
            this.type = type;
            var recordComponents = type.getRecordComponents();
            var parts = new ArrayList<Part>(recordComponents.length);
            var parameters = new Class<?>[recordComponents.length];
            try {
                var lookup = MethodHandles.lookup();
                for (var i = 0; i < recordComponents.length; i++) {
                    var component = recordComponents[i];
                    var accessor = component.getAccessor();
                    accessor.setAccessible(true);
                    var where = "component " + component.getName() + " of record " + type.getName();
                    var handle = lookup.unreflect(accessor).asType(MethodType.methodType(Object.class, Object.class));
                    parts.add(new Part(where, handle, build(component.getGenericType(), where)));
                    parameters[i] = component.getType();
                }

                var constructor = type.getDeclaredConstructor(parameters);
                constructor.setAccessible(true);
                this.constructor = lookup.unreflectConstructor(constructor)
                    .asSpreader(Object[].class, parameters.length)
                    .asType(MethodType.methodType(Object.class, Object[].class));
            } catch (ReflectiveOperationException | RuntimeException e) {
                throw new IllegalArgumentException("Atlantis cannot reach the components or the canonical constructor of record "
                    + type.getName() + ".", e);
            }

            this.parts = List.copyOf(parts);
        }

        /**
         * Writes each component.
         *
         * @param buffer the buffer to write to
         * @param value the record
         * @param depth the nesting depth of the value
         */
        @Override
        public void encode(RegistryFriendlyByteBuf buffer, Object value, int depth) {
            for (var component : this.parts) {
                Object part;
                try {
                    part = (Object) component.accessor().invokeExact(value);
                } catch (Throwable e) {
                    throw unchecked(e);
                }

                encodeNonNull(component.codec(), buffer, part, component.where(), depth);
            }
        }

        /**
         * Reads each component and constructs the record.
         *
         * @param buffer the buffer to read from
         * @param depth the nesting depth of the value
         * @return the record
         * @throws DecoderException if the canonical constructor refuses the values
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, int depth) {
            var values = new Object[this.parts.size()];
            for (var i = 0; i < values.length; i++) {
                values[i] = this.parts.get(i).codec().decode(buffer, depth);
            }

            try {
                return (Object) this.constructor.invokeExact(values);
            } catch (Error e) {
                throw e;
            } catch (Throwable e) {
                throw new DecoderException("Record " + this.type.getName() + " refused the decoded values: " + e.getMessage(), e);
            }
        }

        /**
         * @return the sum of the fewest bytes of each component
         */
        @Override
        public int minimumSize() {
            var size = 0;
            for (var component : this.parts) {
                size += component.codec().minimumSize();
            }

            return size;
        }

        /**
         * One component of a record.
         *
         * @param where the component, for messages
         * @param accessor the accessor, as {@code (Object) -> Object}
         * @param codec the codec of the component
         */
        private record Part(String where, MethodHandle accessor, ValueCodec codec) {
        }
    }
}
