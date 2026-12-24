package de.waterdu.atlantis.network.internal;

import com.google.common.base.Throwables;
import com.google.common.util.concurrent.ExecutionError;
import com.google.common.util.concurrent.UncheckedExecutionException;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.network.internal.decode.DecodeWork;
import de.waterdu.atlantis.network.internal.decode.OverworkException;
import de.waterdu.atlantis.network.internal.decode.UntrustedContent;
import de.waterdu.atlantis.network.internal.decode.WorkRate;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.util.text.Text;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.VisibleForTesting;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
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
 * {@link BlockPos}, records, and {@link Optional}, {@link List}, {@link Set} and {@link Map} of these. Set elements
 * and map keys can only be {@code boolean}, the number types and their boxes, {@link String}, {@link UUID}, enums and
 * {@link ResourceLocation}, because a client can make many values of the other types with the same hash.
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
 *     {@link Text.Compiled}. A serverbound text gets the text rule of {@link UntrustedContent}: it loses its click
 *     events, hover events and insertions, its selector, score and NBT contents become literal text, and the decode
 *     fails if the text expands to more than the text budget, nests translatable texts deeper than
 *     {@link UntrustedContent#MAX_TRANSLATION_DEPTH} levels, or nests siblings and arguments deeper than
 *     {@link UntrustedContent#MAX_TEXT_DEPTH} levels.</li>
 *     <li>{@link ItemStack}: {@link ItemStack#OPTIONAL_STREAM_CODEC}, so the empty stack is allowed. A serverbound
 *     stack is validated with {@link ItemStack#validatedStreamCodec}, its count must not be more than its maximum
 *     stack size, its components must be valid, and one decode reads at most
 *     {@link UntrustedContent#MAX_STACKS} such stacks. Its names, lore, book pages and inline trim descriptions, also
 *     in the stacks that it holds, get the text rule.</li>
 *     <li>A record: its components in declaration order.</li>
 *     <li>{@link Optional}: a boolean, then the value if it is present.</li>
 *     <li>{@link List}, {@link Set} and {@link Map}: a VarInt length, then the elements, or each key followed by its
 *     value, in encounter order. They decode to unmodifiable collections that keep that order.</li>
 * </ul>
 * A {@code null} value is refused at encode. One decode reads at most {@link #MAX_ELEMENTS} collection elements and
 * map entries, and at most {@link #MAX_ZERO_SIZE_ELEMENTS} more than the bytes it reads. The texts of one serverbound
 * decode, also those in item stacks, expand to a total size of at most {@link #MIN_TEXT_SIZE} plus
 * {@link #TEXT_SIZE_PER_BYTE} for each byte it reads, where the size is the parts that a visit of the texts gives
 * plus their characters. {@link DecodeWork} limits the time of a serverbound decode of a player. A value that nests deeper than the stack of the decoding thread allows fails as a bad
 * value. The codec of each record class is cached until the teardown of the addon that owns the class.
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
     * The most collection elements and map entries that one decode can read. It is more than the elements of a
     * clientbound message of 8 MiB with one-byte elements.
     */
    public static final int MAX_ELEMENTS = 16_777_216;

    /**
     * The elements that one decode can read beyond one element for each readable byte, for elements that take no
     * bytes, such as records without components.
     */
    public static final int MAX_ZERO_SIZE_ELEMENTS = 65_536;

    /**
     * The text size that each serverbound decode can use, whatever its length. It is more than a chat message of
     * translatable texts needs.
     */
    public static final int MIN_TEXT_SIZE = 65_536;

    /**
     * The text size that a serverbound decode can use for each byte that it reads, on top of {@link #MIN_TEXT_SIZE}.
     * A literal text takes about one byte for each character and has a size of one for each character, so a text
     * that the client sends at full length always fits.
     */
    public static final int TEXT_SIZE_PER_BYTE = 4;

    /**
     * The most frames of a {@link StackOverflowError} in a decode that the debug log shows.
     */
    static final int LOGGED_FRAMES = 8;

    private static final String KEY_TYPES = "Set elements and map keys can only be boolean, a number type or its box, "
        + "String, UUID, an enum or ResourceLocation.";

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
     * the addon that owns the class. A class that no addon owns stays cached.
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
        return new RecordCodec<>(type, build(type, "the value", new HashMap<>()));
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
     * @return the leaf types, which are the types with a codec of their own
     */
    @VisibleForTesting
    static Set<Class<?>> leafTypes() {
        return LEAVES.keySet();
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
     * @throws IllegalStateException if an accessor of a record throws an exception
     */
    public void encode(RegistryFriendlyByteBuf buffer, T value) {
        encodeNonNull(this.codec, buffer, value, "The value", 0);
    }

    /**
     * Reads a value from the buffer. A serverbound value came from a client, so it is not trusted: each {@link Text},
     * and each text in an {@link ItemStack}, gets the text rule of {@link UntrustedContent}, which removes events,
     * makes selector, score and NBT contents literal text and refuses a text that expands past the text budget or
     * nests translatable texts too deep. Each {@link ItemStack} is validated. A clientbound value came from the server
     * and is read as it was sent. The time of the decode has no limit here. Atlantis reads the messages of players with
     * {@link #decode(RegistryFriendlyByteBuf, WorkRate, long)}.
     *
     * @param buffer the buffer to read from
     * @param flow the direction of the frame that holds the value
     * @return the value
     * @throws DecoderException if the bytes do not hold a valid value, also if the value nests deeper than the stack
     *     of the thread allows. Then the debug log shows the top frames of the {@link StackOverflowError}.
     */
    public T decode(RegistryFriendlyByteBuf buffer, PacketFlow flow) {
        return this.decode(buffer, flow == PacketFlow.SERVERBOUND ? DecodeWork.unlimited(buffer.readableBytes()) : null);
    }

    /**
     * Reads a value that a player sent, as {@link #decode(RegistryFriendlyByteBuf, PacketFlow)} does for a serverbound
     * value, in the time that the player has.
     *
     * @param buffer the buffer to read from
     * @param rate the time limit of the player
     * @param nowNanos the time in nanoseconds, from the origin of the other calls with the limit
     * @return the value
     * @throws OverworkException if the player has too little time left, or the decode takes too long
     * @throws DecoderException if the bytes do not hold a valid value
     */
    public T decode(RegistryFriendlyByteBuf buffer, WorkRate rate, long nowNanos) {
        return rate.run(buffer.readableBytes(), nowNanos, work -> this.decode(buffer, work));
    }

    /**
     * Reads a value as the first message of a player, with the CPU time and the settings of the server.
     *
     * @param buffer the buffer to read from
     * @return the value
     * @throws DecoderException if the bytes do not hold a valid value, or the decode takes too long
     */
    @VisibleForTesting
    public T decodeAsPlayer(RegistryFriendlyByteBuf buffer) {
        return this.decode(buffer, new WorkRate(), System.nanoTime());
    }

    /**
     * Reads a value from the buffer.
     *
     * @param buffer the buffer to read from
     * @param work the time of the decode if the value came from a client, or {@code null} if it came from the server
     * @return the value
     * @throws DecoderException if the bytes do not hold a valid value, or the decode takes too long
     */
    @SuppressWarnings("unchecked")
    private T decode(RegistryFriendlyByteBuf buffer, @Nullable DecodeWork work) {
        var readable = buffer.readableBytes();
        var untrusted = work == null ? null : new UntrustedContent(MIN_TEXT_SIZE + (long) TEXT_SIZE_PER_BYTE * readable, work);
        var decoding = new Decoding(untrusted, work, elementBudget(readable));
        try {
            return (T) this.codec.decode(buffer, decoding, 0);
        } catch (DecoderException e) {
            throw e;
        } catch (UncheckedExecutionException e) {
            throw Throwables.getRootCause(e) instanceof DecoderException cause ? cause
                : new DecoderException("Cannot decode " + this.type.getTypeName() + ": " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new DecoderException("Cannot decode " + this.type.getTypeName() + ": " + e.getMessage(), e);
        } catch (StackOverflowError e) {
            throw this.overflowed(e);
        } catch (ExecutionError e) {
            if (Throwables.getRootCause(e) instanceof StackOverflowError overflow) {
                throw this.overflowed(overflow);
            }

            throw e;
        } finally {
            if (work != null) {
                work.finish();
            }
        }
    }

    /**
     * Logs a stack overflow of the decode, and makes the exception for it.
     *
     * @param error the stack overflow. The cache of vanilla that keeps encoded components wraps it.
     * @return the exception
     */
    private DecoderException overflowed(StackOverflowError error) {
        logOverflow(this.type.getTypeName(), error);
        return new DecoderException("Cannot decode " + this.type.getTypeName() + ": the value nests deeper than the stack allows.");
    }

    /**
     * Logs at debug the top {@link #LOGGED_FRAMES} frames of a stack overflow in a decode. The frames show where the
     * recursion is, so a developer can tell a fault of addon code that the decode runs, such as a canonical
     * constructor, from a client that sent a value that nests too deep. The error is not kept.
     *
     * @param what the name of the value that the decode read
     * @param error the stack overflow
     */
    public static void logOverflow(String what, StackOverflowError error) {
        if (!AtlantisLogger.isEnabled(AtlantisLogger.Severity.DEBUG)) {
            return;
        }

        var trace = error.getStackTrace();
        var frames = new StringBuilder();
        for (var i = 0; i < Math.min(trace.length, LOGGED_FRAMES); i++) {
            frames.append("\n\tat ").append(trace[i]);
        }

        AtlantisLogger.debug("A decode of {} overflowed the stack. The top frames:{}", what, frames);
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
        var created = new RecordCodec<>(type, RecordValueCodec.of(type, new HashMap<>()));
        var existing = CACHE.putIfAbsent(type, created);
        if (existing != null) {
            return existing;
        }

        AddonContext.recordForOwnerOf(type, () -> CACHE.remove(type, created));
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
                var arguments = parameterized.getActualTypeArguments();
                if ((raw == Set.class || raw == Map.class) && !isKeyType(arguments[0])) {
                    throw new IllegalArgumentException(where + " has the type " + whole.getTypeName() + ", which holds the set "
                        + "element or map key type " + arguments[0].getTypeName() + ". " + KEY_TYPES);
                }

                for (var argument : arguments) {
                    check(argument, whole, where, checked);
                }

                return;
            }
        }

        var in = type.equals(whole) ? "" : " in " + whole.getTypeName();
        throw new IllegalArgumentException(where + " has the unsupported type " + type.getTypeName() + in + ". " + SUPPORTED);
    }

    /**
     * @param type a type
     * @return whether the type can be a set element or a map key
     */
    private static boolean isKeyType(Type type) {
        if (!(type instanceof Class<?> clazz)) {
            return false;
        }

        var leaf = LEAVES.get(clazz);
        return clazz.isEnum() || (leaf != null && leaf.key());
    }

    /**
     * Builds the codec of a type that {@link #requireSupported(Type)} accepted, with the codecs of all types that it
     * holds. Thus, a record that Atlantis cannot reach fails here and not in a decode, and no codec looks up another
     * one after the teardown of the addon.
     *
     * @param type the type
     * @param where the component or value of the type, for messages
     * @param records the codecs of the records that are built or being built, by class
     * @return the codec
     * @throws IllegalArgumentException if Atlantis cannot reach a record
     */
    private static ValueCodec build(Type type, String where, Map<Class<?>, RecordValueCodec> records) {
        if (type instanceof ParameterizedType parameterized) {
            var raw = parameterized.getRawType();
            var arguments = parameterized.getActualTypeArguments();
            if (raw == Optional.class) {
                return new OptionalCodec(build(arguments[0], "the value of " + where, records), "the value of " + where);
            }

            if (raw == List.class) {
                return new ListCodec(build(arguments[0], "an element of " + where, records), "an element of " + where);
            }

            if (raw == Set.class) {
                return new SetCodec(build(arguments[0], "an element of " + where, records), "an element of " + where);
            }

            return new MapCodec(build(arguments[0], "a key of " + where, records), build(arguments[1], "a value of " + where, records), where);
        }

        var clazz = (Class<?>) type;
        var leaf = LEAVES.get(clazz);
        if (leaf != null) {
            return new LeafCodec(leaf);
        }

        if (clazz.isEnum()) {
            return new EnumCodec(clazz, clazz.getEnumConstants());
        }

        return new NestedRecordCodec(RecordValueCodec.of(clazz, records));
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
     * Reads the length of a collection, checks that the bytes left can hold it, and takes it from the element budget
     * of the decode.
     *
     * @param buffer the buffer to read from
     * @param minimumElementSize the fewest bytes that an element takes, or {@code 0} if it is not known
     * @param decoding the state of the decode
     * @param where the elements, for the message
     * @return the length
     * @throws DecoderException if the length is negative, more than the bytes left can hold, or more than the budget
     *     left
     */
    private static int readLength(RegistryFriendlyByteBuf buffer, int minimumElementSize, Decoding decoding, String where) {
        var length = VarInt.read(buffer);
        if (length < 0 || (minimumElementSize > 0 && length > buffer.readableBytes() / minimumElementSize)) {
            throw new DecoderException("The length " + length + " of " + where + " is not possible.");
        }

        decoding.take(length, where);
        return length;
    }

    /**
     * @param readableBytes the bytes that the decode can read
     * @return the most collection elements and map entries that the decode can read
     */
    private static int elementBudget(int readableBytes) {
        return (int) Math.min(MAX_ELEMENTS, (long) readableBytes + MAX_ZERO_SIZE_ELEMENTS);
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
     * @return the codecs of the leaf types, by class
     */
    private static Map<Class<?>, Leaf> leaves() {
        var map = new LinkedHashMap<Class<?>, Leaf>();
        putBoth(map, boolean.class, Boolean.class, Leaf.key("boolean", ByteBufCodecs.BOOL, 1));
        putBoth(map, byte.class, Byte.class, Leaf.key("byte", ByteBufCodecs.BYTE, 1));
        putBoth(map, short.class, Short.class, Leaf.key("short", ByteBufCodecs.SHORT, 2));
        putBoth(map, int.class, Integer.class, Leaf.key("int", ByteBufCodecs.VAR_INT, 1));
        putBoth(map, long.class, Long.class, Leaf.key("long", ByteBufCodecs.VAR_LONG, 1));
        putBoth(map, float.class, Float.class, Leaf.key("float", ByteBufCodecs.FLOAT, 4));
        putBoth(map, double.class, Double.class, Leaf.key("double", ByteBufCodecs.DOUBLE, 8));
        map.put(String.class, Leaf.key("String", ByteBufCodecs.stringUtf8(MAX_STRING_LENGTH), 1));
        map.put(UUID.class, Leaf.key("UUID", UUIDUtil.STREAM_CODEC, 16));
        map.put(ResourceLocation.class, Leaf.key("ResourceLocation", ResourceLocation.STREAM_CODEC, 1));
        map.put(Text.class, new Leaf("Text", ComponentSerialization.STREAM_CODEC.<Text>map(Text.Compiled::of, text -> text.compile(false)),
            (buffer, untrusted) -> Text.Compiled.of(untrusted.readText(buffer)), 1, false));
        map.put(ItemStack.class, new Leaf("ItemStack", ItemStack.OPTIONAL_STREAM_CODEC, serverboundStacks(), 1, false));
        map.put(BlockPos.class, Leaf.trusted("BlockPos", BlockPos.STREAM_CODEC, 8, false));
        return Collections.unmodifiableMap(map);
    }

    /**
     * Gives the reader of a serverbound item stack: {@link UntrustedContent#readStack}, which checks that the stack
     * encodes, then the checks of a strict stack, which are that the count is not more than the maximum stack size and
     * that the components are valid, and then the text rule of {@link UntrustedContent}.
     *
     * @return the reader
     */
    private static ServerboundReader serverboundStacks() {
        return (buffer, untrusted) -> untrusted.stack(validateStack(untrusted.readStack(buffer)));
    }

    /**
     * Checks a stack that a client sent.
     *
     * @param stack the stack
     * @return the stack
     * @throws DecoderException if the count is more than the maximum stack size, or a component is not valid
     */
    private static ItemStack validateStack(ItemStack stack) {
        if (stack.isEmpty()) {
            return stack;
        }

        if (stack.getCount() > stack.getMaxStackSize()) {
            throw new DecoderException("The stack size " + stack.getCount() + " is more than the maximum of "
                + stack.getMaxStackSize() + ".");
        }

        ItemStack.validateComponents(stack.getComponents()).getOrThrow(DecoderException::new);
        return stack;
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
         * @param decoding the state of the decode
         * @param depth the nesting depth of the value
         * @return the value
         */
        Object decode(RegistryFriendlyByteBuf buffer, Decoding decoding, int depth);

        /**
         * @return the fewest bytes that a value takes, or {@code 0} if it is not known
         */
        int minimumSize();
    }

    /**
     * Reads a serverbound value of a leaf type.
     */
    @FunctionalInterface
    private interface ServerboundReader {

        /**
         * Reads a value that a client sent.
         *
         * @param buffer the buffer to read from
         * @param untrusted the state of the decode for texts and item stacks
         * @return the value
         */
        Object read(RegistryFriendlyByteBuf buffer, UntrustedContent untrusted);
    }

    /**
     * A type with a vanilla stream codec.
     *
     * @param name the name of the type in a schema
     * @param codec the stream codec, which writes each value and reads a clientbound value
     * @param serverbound the reader of a serverbound value, which does not trust the client
     * @param minimumSize the fewest bytes that a value takes
     * @param key whether the type can be a set element or a map key, because a client cannot make many values with
     *     the same hash that slow down a hash map
     */
    private record Leaf(String name, StreamCodec<? super RegistryFriendlyByteBuf, ?> codec, ServerboundReader serverbound,
                        int minimumSize, boolean key) {

        /**
         * Creates a leaf that can be a set element or a map key, with one codec for both directions.
         *
         * @param name the name of the type in a schema
         * @param codec the stream codec
         * @param minimumSize the fewest bytes that a value takes
         * @return the leaf
         */
        static Leaf key(String name, StreamCodec<? super RegistryFriendlyByteBuf, ?> codec, int minimumSize) {
            return trusted(name, codec, minimumSize, true);
        }

        /**
         * Creates a leaf with one codec for both directions, for a type whose values a client cannot make harmful.
         *
         * @param name the name of the type in a schema
         * @param codec the stream codec
         * @param minimumSize the fewest bytes that a value takes
         * @param key whether the type can be a set element or a map key
         * @return the leaf
         */
        static Leaf trusted(String name, StreamCodec<? super RegistryFriendlyByteBuf, ?> codec, int minimumSize, boolean key) {
            return new Leaf(name, codec, (buffer, untrusted) -> codec.decode(buffer), minimumSize, key);
        }
    }

    /**
     * The state of one decode.
     */
    private static final class Decoding {

        private final @Nullable UntrustedContent untrusted;
        private final @Nullable DecodeWork work;
        private int budget;

        /**
         * Creates the state of a decode.
         *
         * @param untrusted the state for texts and item stacks if the value came from a client, or {@code null} if
         *     it came from the server
         * @param work the time of the decode if the value came from a client, or {@code null} if it came from the
         *     server
         * @param budget the most collection elements and map entries that the decode can read
         */
        Decoding(@Nullable UntrustedContent untrusted, @Nullable DecodeWork work, int budget) {
            this.untrusted = untrusted;
            this.work = work;
            this.budget = budget;
        }

        /**
         * @return the state for texts and item stacks if the value came from a client, or {@code null} if it came
         *     from the server
         */
        @Nullable UntrustedContent untrusted() {
            return this.untrusted;
        }

        /**
         * Takes elements from the budget.
         *
         * @param count the number of elements
         * @param where the elements, for the message
         * @throws DecoderException if the budget has fewer elements left
         */
        void take(int count, String where) {
            if (count > this.budget) {
                throw new DecoderException("The length " + count + " of " + where + " is more than the element budget "
                    + "that the decode has left (" + this.budget + ").");
            }

            this.budget -= count;
        }

        /**
         * Counts one element that the decode reads.
         */
        void step() {
            if (this.work != null) {
                this.work.step(1L);
            }
        }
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
         * Reads the value with the stream codec, or with the serverbound reader if a client sent it.
         *
         * @param buffer the buffer to read from
         * @param decoding the state of the decode
         * @param depth the nesting depth of the value
         * @return the value
         */
        @Override
        @SuppressWarnings("unchecked")
        public Object decode(RegistryFriendlyByteBuf buffer, Decoding decoding, int depth) {
            var untrusted = decoding.untrusted();
            if (untrusted == null) {
                return ((StreamCodec<RegistryFriendlyByteBuf, Object>) this.leaf.codec()).decode(buffer);
            }
            return this.leaf.serverbound().read(buffer, untrusted);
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
     * @param constants the constants, kept because the class makes a new array for each call
     */
    private record EnumCodec(Class<?> type, Object[] constants) implements ValueCodec {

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
         * @param decoding the state of the decode
         * @param depth the nesting depth of the value
         * @return the enum constant
         * @throws DecoderException if the enum has no constant with the ordinal
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, Decoding decoding, int depth) {
            var ordinal = VarInt.read(buffer);
            if (ordinal < 0 || ordinal >= this.constants.length) {
                throw new DecoderException(this.type.getName() + " has no constant with the ordinal " + ordinal + ".");
            }
            return this.constants[ordinal];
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
     * Encodes a record inside another value, one level deeper.
     *
     * @param codec the codec of the record
     */
    private record NestedRecordCodec(RecordValueCodec codec) implements ValueCodec {

        /**
         * Writes the record.
         *
         * @param buffer the buffer to write to
         * @param value the record
         * @param depth the nesting depth of the value
         */
        @Override
        public void encode(RegistryFriendlyByteBuf buffer, Object value, int depth) {
            this.codec.encode(buffer, value, deeperForEncode(depth));
        }

        /**
         * Reads the record.
         *
         * @param buffer the buffer to read from
         * @param decoding the state of the decode
         * @param depth the nesting depth of the value
         * @return the record
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, Decoding decoding, int depth) {
            return this.codec.decode(buffer, decoding, deeperForDecode(depth));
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
         * @param decoding the state of the decode
         * @param depth the nesting depth of the value
         * @return the optional
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, Decoding decoding, int depth) {
            if (!buffer.readBoolean()) {
                return Optional.empty();
            }
            return Optional.of(this.value.decode(buffer, decoding, deeperForDecode(depth)));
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
         * @param decoding the state of the decode
         * @param depth the nesting depth of the value
         * @return an unmodifiable list
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, Decoding decoding, int depth) {
            var next = deeperForDecode(depth);
            var length = readLength(buffer, this.element.minimumSize(), decoding, this.where);
            var list = new ArrayList<>(Math.min(length, 256));
            for (var i = 0; i < length; i++) {
                decoding.step();
                list.add(this.element.decode(buffer, decoding, next));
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
         * @param decoding the state of the decode
         * @param depth the nesting depth of the value
         * @return an unmodifiable set that keeps the order of the elements
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, Decoding decoding, int depth) {
            var next = deeperForDecode(depth);
            var length = readLength(buffer, this.element.minimumSize(), decoding, this.where);
            var set = new LinkedHashSet<>(Math.min(length, 256));
            for (var i = 0; i < length; i++) {
                decoding.step();
                set.add(this.element.decode(buffer, decoding, next));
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
         * @param decoding the state of the decode
         * @param depth the nesting depth of the value
         * @return an unmodifiable map that keeps the order of the entries
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, Decoding decoding, int depth) {
            var next = deeperForDecode(depth);
            var length = readLength(buffer, this.key.minimumSize() + this.value.minimumSize(), decoding, "the entries of " + this.where);
            var map = new LinkedHashMap<>(Math.min(length, 256));
            for (var i = 0; i < length; i++) {
                decoding.step();
                var key = this.key.decode(buffer, decoding, next);
                map.put(key, this.value.decode(buffer, decoding, next));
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
        private final List<Part> parts = new ArrayList<>();
        private final MethodHandle constructor;

        /**
         * Finds the canonical constructor. {@link #of} adds the components.
         *
         * @param type the record class, which {@link #requireSupported(Type)} accepted
         * @throws IllegalArgumentException if Atlantis cannot reach the constructor
         */
        private RecordValueCodec(Class<?> type) {
            this.type = type;
            var recordComponents = type.getRecordComponents();
            var parameters = new Class<?>[recordComponents.length];
            try {
                for (var i = 0; i < recordComponents.length; i++) {
                    parameters[i] = recordComponents[i].getType();
                }

                var constructor = type.getDeclaredConstructor(parameters);
                constructor.setAccessible(true);
                this.constructor = MethodHandles.lookup().unreflectConstructor(constructor)
                    .asSpreader(Object[].class, parameters.length)
                    .asType(MethodType.methodType(Object.class, Object[].class));
            } catch (ReflectiveOperationException | RuntimeException e) {
                throw unreachable(type, e);
            }
        }

        /**
         * Gives the codec of a record class with the codec of each component. A record that holds itself gets the
         * codec that is being built.
         *
         * @param type the record class, which {@link #requireSupported(Type)} accepted
         * @param records the codecs of the records that are built or being built, by class
         * @return the codec
         * @throws IllegalArgumentException if Atlantis cannot reach the accessors or the constructor of the record or
         *     of a record that it holds
         */
        static RecordValueCodec of(Class<?> type, Map<Class<?>, RecordValueCodec> records) {
            var known = records.get(type);
            if (known != null) {
                return known;
            }

            var created = new RecordValueCodec(type);
            records.put(type, created);
            for (var component : type.getRecordComponents()) {
                var where = "component " + component.getName() + " of record " + type.getName();
                created.parts.add(new Part(where, accessor(type, component), build(component.getGenericType(), where, records)));
            }

            return created;
        }

        /**
         * Finds the accessor of a component.
         *
         * @param type the record class
         * @param component the component
         * @return the accessor, as {@code (Object) -> Object}
         * @throws IllegalArgumentException if Atlantis cannot reach the accessor
         */
        private static MethodHandle accessor(Class<?> type, RecordComponent component) {
            try {
                var accessor = component.getAccessor();
                accessor.setAccessible(true);
                return MethodHandles.lookup().unreflect(accessor).asType(MethodType.methodType(Object.class, Object.class));
            } catch (ReflectiveOperationException | RuntimeException e) {
                throw unreachable(type, e);
            }
        }

        /**
         * @param type the record class
         * @param error why Atlantis cannot reach it
         * @return the exception to throw
         */
        private static IllegalArgumentException unreachable(Class<?> type, Exception error) {
            return new IllegalArgumentException("Atlantis cannot reach the components or the canonical constructor of record "
                + type.getName() + ".", error);
        }

        /**
         * Writes each component.
         *
         * @param buffer the buffer to write to
         * @param value the record
         * @param depth the nesting depth of the value
         * @throws IllegalStateException if an accessor of the record throws an exception
         */
        @Override
        public void encode(RegistryFriendlyByteBuf buffer, Object value, int depth) {
            for (var component : this.parts) {
                Object part;
                try {
                    part = (Object) component.accessor().invokeExact(value);
                } catch (Error e) {
                    throw e;
                } catch (Throwable e) {
                    throw new IllegalStateException(capitalize(component.where()) + " cannot be read: " + e, e);
                }

                encodeNonNull(component.codec(), buffer, part, component.where(), depth);
            }
        }

        /**
         * Reads each component and constructs the record.
         *
         * @param buffer the buffer to read from
         * @param decoding the state of the decode
         * @param depth the nesting depth of the value
         * @return the record
         * @throws DecoderException if the canonical constructor refuses the values
         */
        @Override
        public Object decode(RegistryFriendlyByteBuf buffer, Decoding decoding, int depth) {
            var values = new Object[this.parts.size()];
            for (var i = 0; i < values.length; i++) {
                values[i] = this.parts.get(i).codec().decode(buffer, decoding, depth);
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
         * @return {@code 0}, because the size is not computed for records, which can hold themselves
         */
        @Override
        public int minimumSize() {
            return 0;
        }

        /**
         * One component of a record.
         *
         * @param where the component, for messages
         * @param accessor the accessor, as {@code (Object) -> Object}
         * @param codec the codec of the component
         */
        private record Part(String where, MethodHandle accessor, ValueCodec codec) {}
    }
}
