package de.waterdu.atlantis.network.internal.decode;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.ListBuilder;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.DecoderException;
import net.minecraft.commands.arguments.selector.EntitySelectorParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/**
 * Registry ops that read a value of a client. They give the same results as vanilla's ops, but tell each step to a
 * {@link DecodeWork}, so that a decode that takes too long ends. The check that a stack encodes uses them too. A codec
 * that gets its ops from the registries of {@link #limit(RegistryFriendlyByteBuf, DecodeWork)} uses them, which are the
 * codecs of texts and of each data component type without a stream codec of its own. A codec that uses
 * {@link net.minecraft.nbt.NbtOps#INSTANCE} itself tells no steps, but its time counts for the player.
 * <p>
 * Two forms that vanilla does not write are refused, because vanilla works on them in one long call:
 * <ul>
 *     <li>A hover event of an item or an entity in the form of before 1.16, whose {@code value} is a text. Vanilla
 *     makes a string of that text while it decodes, and a small text can expand to a very large string.</li>
 *     <li>Values that nest in strings of JSON or SNBT deeper than {@link #MAX_NESTING} levels, such as the name of
 *     an item in a hover event in the name of an item. The size of such a string can double at each level when the
 *     value is encoded again.</li>
 * </ul>
 *
 * @param <T> the type of the values that the ops read
 */
@NullMarked
final class UntrustedOps<T> extends RegistryOps<T> {

    /**
     * The most levels of values in strings that a value can nest. The decode of the name of a stack starts outside a
     * string, and the check that it encodes starts in one, so names in hover events can nest one level less.
     */
    static final int MAX_NESTING = 5;

    private static final String ACTION = "action";

    private static final String VALUE = "value";

    private static final String SELECTOR = "selector";

    private static final Set<String> EXPANDED_ACTIONS = Set.of("show_item", "show_entity");

    private static final Pattern COLOR = Pattern.compile("#[0-9A-Fa-f]{6}");

    private final RegistryInfoLookup registries;

    private final DecodeWork work;

    private final IntSupplier blocks;

    private final int nesting;

    /**
     * Creates the ops.
     *
     * @param delegate the ops that do the work
     * @param registries the registries
     * @param work the time of the decode
     * @param blocks gives the number of blocks of the game
     * @param nesting the number of strings that enclose the value
     */
    private UntrustedOps(DynamicOps<T> delegate, RegistryInfoLookup registries, DecodeWork work, IntSupplier blocks, int nesting) {
        super(delegate, registries);
        this.registries = registries;
        this.work = work;
        this.blocks = blocks;
        this.nesting = nesting;
    }

    /**
     * Gives a view of a buffer whose registries give these ops. A read of the view moves the reader index of the buffer
     * too. A stack that is read from the view with {@link net.minecraft.world.item.ItemStack#validatedStreamCodec} is
     * also checked with these ops.
     *
     * @param buffer the buffer
     * @param work the time of the decode, one for all values of a message or packet
     * @return the view
     */
    static RegistryFriendlyByteBuf limit(RegistryFriendlyByteBuf buffer, DecodeWork work) {
        var access = new LimitedAccess(buffer.registryAccess(), work, buffer);
        return Mods.isDelegatePresent(ModLoaderDelegate.class) ? Mods.modLoader().withRegistries(buffer, access) : new RegistryFriendlyByteBuf(buffer, access);
    }

    /**
     * Gives ops that read a tag, for a caller that makes no text of the errors.
     *
     * @param access the registries
     * @param work the time of the decode
     * @return the ops
     */
    static RegistryOps<Tag> tags(RegistryAccess access, DecodeWork work) {
        var ops = new LimitedAccess(access, work, null).createSerializationContext(NbtOps.INSTANCE);
        work.startValueWithoutErrorText();
        return ops;
    }

    /**
     * Checks if vanilla's cache of encoded components must not be used. Two threads that encode the same component at the
     * same time share one load of the cache: one thread waits for the other, and gets its {@link OverworkException} too. The
     * packets of vanilla decode on many network threads, so with the cache a player could be refused for the time of another
     * one, and some players could stop all threads for the time of one.
     *
     * @return {@code true} if a component must encode without the cache
     */
    boolean skipsCache() {
        return this.work.kind() == DecodeKind.ITEM_PACKET;
    }

    /**
     * Compares the ops as vanilla does, and the strings that enclose the value. The {@link DecodeWork} does not count, so
     * vanilla finds the components that an earlier decode encoded in its cache. The cache encodes with the ops of the
     * caller, and gives only the encoded value of the earlier ones, so no decode uses the time of another.
     *
     * @param other the other object
     * @return {@code true} if both ops encode a value to the same result
     */
    @Override
    public boolean equals(@Nullable Object other) {
        return super.equals(other) && other instanceof UntrustedOps<?> ops && this.nesting == ops.nesting;
    }

    /**
     * @return a hash that agrees with {@link #equals(Object)}
     */
    @Override
    public int hashCode() {
        return 31 * super.hashCode() + this.nesting;
    }

    /**
     * Gives ops for a value in a string of this value.
     *
     * @param ops the ops that read the value in the string
     * @param <U> the type of the values that the ops read
     * @return the ops
     * @throws DecoderException if the value nests in more than {@link #MAX_NESTING} strings
     */
    @Override
    public <U> RegistryOps<U> withParent(DynamicOps<U> ops) {
        this.work.step(1L);
        if (this.nesting >= MAX_NESTING) {
            throw new DecoderException("The value nests in strings too deep.");
        }

        return new UntrustedOps<>(ops, this.registries, this.work, this.blocks, this.nesting + 1);
    }

    /**
     * Makes a string, for the check that a value encodes.
     *
     * @param value the string
     * @return the value
     */
    @Override
    public T createString(String value) {
        this.work.stepText(value.length());
        return super.createString(value);
    }

    /**
     * Starts a map, for the check that a value encodes.
     *
     * @return the builder
     */
    @Override
    public RecordBuilder<T> mapBuilder() {
        this.work.step(1L);
        return super.mapBuilder();
    }

    /**
     * Starts a list, for the check that a value encodes.
     *
     * @return the builder
     */
    @Override
    public ListBuilder<T> listBuilder() {
        this.work.stepList();
        return super.listBuilder();
    }

    /**
     * Converts a value, and counts each part of it.
     *
     * @param outOps the ops that make the result
     * @param input the value
     * @param <U> the type of the result
     * @return the result
     */
    @Override
    public <U> U convertTo(DynamicOps<U> outOps, T input) {
        this.takeAll(input);
        return super.convertTo(outOps, input);
    }

    /**
     * Reads a number.
     *
     * @param input the value
     * @return the number, or an error
     */
    @Override
    public DataResult<Number> getNumberValue(T input) {
        this.work.step(1L);
        return this.checked(super.getNumberValue(input), "Not a number");
    }

    /**
     * Reads a boolean.
     *
     * @param input the value
     * @return the boolean, or an error
     */
    @Override
    public DataResult<Boolean> getBooleanValue(T input) {
        this.work.step(1L);
        return this.checked(super.getBooleanValue(input), "Not a boolean");
    }

    /**
     * Reads a string, and checks that a codec can parse it.
     *
     * @param input the value
     * @return the string, or an error
     */
    @Override
    public DataResult<String> getStringValue(T input) {
        var result = super.getStringValue(input);
        var string = result.result().orElse("");
        this.work.stepText(string.length());
        this.work.stepParse(string);
        if (string.startsWith("#") && !COLOR.matcher(string).matches() && ResourceLocation.tryParse(string.substring(1)) != null) {
            this.work.tag(this.blocks.getAsInt());
        }

        return this.checked(result, "Not a string");
    }

    /**
     * Reads the entries of a map, and counts each entry that the caller takes.
     *
     * @param input the value
     * @return the entries, or an error
     */
    @Override
    public DataResult<Stream<Pair<T, T>>> getMapValues(T input) {
        this.work.step(1L);
        return this.checked(super.getMapValues(input).map(this::counted), "Not a map");
    }

    /**
     * Reads the entries of a map, and counts each entry that the caller takes.
     *
     * @param input the value
     * @return the entries, or an error
     */
    @Override
    public DataResult<Consumer<BiConsumer<T, T>>> getMapEntries(T input) {
        this.work.step(1L);
        return this.checked(super.getMapEntries(input).map(entries -> consumer -> {
            var elements = new Elements();
            entries.accept((key, value) -> {
                elements.next();
                consumer.accept(key, value);
            });
        }), "Not a map");
    }

    /**
     * Reads a map, which counts each look at a key and each entry that the caller takes.
     *
     * @param input the value
     * @return the map, or an error
     */
    @Override
    public DataResult<MapLike<T>> getMap(T input) {
        this.work.step(1L);
        return this.checked(super.getMap(input).map(LimitedMap::new), "Not a map");
    }

    /**
     * Reads a list, and counts each element that the caller takes.
     *
     * @param input the value
     * @return the elements, or an error
     */
    @Override
    public DataResult<Stream<T>> getStream(T input) {
        this.work.step(1L);
        return this.checked(super.getStream(input).map(this::counted), "Not a list");
    }

    /**
     * Reads a list, and counts each element that the caller takes.
     *
     * @param input the value
     * @return the elements, or an error
     */
    @Override
    public DataResult<Consumer<Consumer<T>>> getList(T input) {
        this.work.step(1L);
        return this.checked(super.getList(input).map(list -> consumer -> {
            var elements = new Elements();
            list.accept(element -> {
                elements.next();
                consumer.accept(element);
            });
        }), "Not a list");
    }

    /**
     * Reads bytes, and counts each part of the value.
     *
     * @param input the value
     * @return the bytes, or an error
     */
    @Override
    public DataResult<ByteBuffer> getByteBuffer(T input) {
        this.takeAll(input);
        return this.checked(super.getByteBuffer(input), "Not a list of bytes");
    }

    /**
     * Reads integers, and counts each part of the value.
     *
     * @param input the value
     * @return the integers, or an error
     */
    @Override
    public DataResult<IntStream> getIntStream(T input) {
        this.takeAll(input);
        return this.checked(super.getIntStream(input), "Not a list of integers");
    }

    /**
     * Reads long integers, and counts each part of the value.
     *
     * @param input the value
     * @return the long integers, or an error
     */
    @Override
    public DataResult<LongStream> getLongStream(T input) {
        this.takeAll(input);
        return this.checked(super.getLongStream(input), "Not a list of long integers");
    }

    /**
     * Gives a result an error text that does not hold the value. Vanilla writes the whole value in each error, and
     * an error holds the text of each error inside it, so the text of a deep value would be very long.
     *
     * @param result the result
     * @param error the error text
     * @param <R> the type of the result
     * @return the result
     */
    private <R> DataResult<R> checked(DataResult<R> result, String error) {
        return result.isSuccess() ? result : DataResult.error(() -> error);
    }

    /**
     * @param stream the elements
     * @param <E> the type of the elements
     * @return the elements, each counted when the caller takes it
     */
    private <E> Stream<E> counted(Stream<E> stream) {
        var elements = new Elements();
        return stream.map(element -> {
            elements.next();
            return element;
        });
    }

    /**
     * Checks if vanilla parses a selector without a warning in the log.
     *
     * @param pattern the selector
     * @return {@code true} if it is valid
     */
    private boolean isValidSelector(String pattern) {
        this.work.stepParse(pattern);
        try {
            new EntitySelectorParser(new StringReader(pattern), true).parse();
            return true;
        } catch (CommandSyntaxException e) {
            return false;
        }
    }

    /**
     * Counts each part of a value.
     *
     * @param value a tag, a JSON element or another value, which counts one
     */
    private void takeAll(@Nullable Object value) {
        this.work.step(1L);
        switch (value) {
            case CompoundTag compound -> {
                for (var key : compound.getAllKeys()) {
                    this.takeAll(compound.get(key));
                }
            }
            case ListTag list -> list.forEach(this::takeAll);
            case ByteArrayTag bytes -> this.work.stepText(bytes.size());
            case IntArrayTag integers -> this.work.stepText(integers.size());
            case LongArrayTag longs -> this.work.stepText(longs.size());
            case StringTag string -> this.work.stepText(string.getAsString().length());
            case JsonArray array -> array.forEach(this::takeAll);
            case JsonObject object -> object.asMap().values().forEach(this::takeAll);
            case JsonPrimitive primitive when primitive.isString() -> this.work.stepText(primitive.getAsString().length());
            case null, default -> {}
        }
    }

    /**
     * Counts the elements of one list or map as the caller takes them.
     */
    private final class Elements {

        private final long start = UntrustedOps.this.work.characters();

        private int count;

        /**
         * Counts the next element.
         */
        void next() {
            UntrustedOps.this.work.element(this.count++, this.start);
        }
    }

    /**
     * A map that counts each look at a key.
     */
    private final class LimitedMap implements MapLike<T> {

        private final MapLike<T> map;

        /**
         * Creates the view of a map.
         *
         * @param map the map
         */
        LimitedMap(MapLike<T> map) {
            this.map = map;
        }

        /**
         * Gives the value of a key.
         *
         * @param key the key
         * @return the value, or {@code null} if there is none
         */
        @Override
        public @Nullable T get(T key) {
            UntrustedOps.this.work.step(1L);
            return this.map.get(key);
        }

        /**
         * Gives the value of a key. An invalid selector takes time from the player, because vanilla writes a line to the
         * log for it.
         *
         * @param key the key
         * @return the value, or {@code null} if there is none
         * @throws DecoderException if the value is the text of a hover event of before 1.16 that vanilla would expand
         */
        @Override
        public @Nullable T get(String key) {
            UntrustedOps.this.work.step(1L);
            var value = this.map.get(key);
            if (value == null) {
                return null;
            }

            if (VALUE.equals(key)) {
                this.requireNoExpandedText();
            } else if (SELECTOR.equals(key) && !UntrustedOps.super.getStringValue(value).result().map(UntrustedOps.this::isValidSelector).orElse(true)) {
                UntrustedOps.this.work.chargeLogLine();
            }

            return value;
        }

        /**
         * Gives the entries.
         *
         * @return the entries, each counted when the caller takes it
         */
        @Override
        public Stream<Pair<T, T>> entries() {
            return UntrustedOps.this.counted(this.map.entries());
        }

        /**
         * Gives a short text for an error that names the map.
         *
         * @return the text
         */
        @Override
        public String toString() {
            return "the map";
        }

        /**
         * Refuses the map if it is a hover event whose {@code value} vanilla would make a string of.
         *
         * @throws DecoderException if it is one
         */
        private void requireNoExpandedText() {
            var action = this.map.get(ACTION);
            if (action != null && UntrustedOps.super.getStringValue(action).result().filter(EXPANDED_ACTIONS::contains).isPresent()) {
                throw new DecoderException("A hover event of an item or an entity has the form of before 1.16.");
            }
        }
    }

    /**
     * The registries of a buffer that give these ops.
     *
     * @param access the registries
     * @param work the time of the decode
     * @param buffer the buffer, or {@code null} for the registries of ops, which vanilla can keep in its cache of encoded
     *     components
     */
    private record LimitedAccess(RegistryAccess access, DecodeWork work, @Nullable ByteBuf buffer) implements RegistryAccess {

        /**
         * Gives a registry. The stream codecs ask for one at each item, block or other entry. A stream codec asks for the
         * blocks after it read the ID of a block, or the zero that stands for a tag, so a zero before the read position
         * counts as a tag.
         *
         * @param registryKey the key of the registry
         * @param <E> the type of the entries
         * @return the registry, or empty if there is none
         */
        @Override
        public <E> Optional<Registry<E>> registry(ResourceKey<? extends Registry<? extends E>> registryKey) {
            if (this.buffer == null) {
                this.work.step(1L);
            } else {
                this.work.stepBytes(this.buffer.readerIndex());
            }

            if (this.buffer != null && registryKey.equals(Registries.BLOCK) && this.buffer.readerIndex() > 0
                && this.buffer.getByte(this.buffer.readerIndex() - 1) == 0) {
                this.work.tag(this.blocks());
            }

            return this.access.registry(registryKey);
        }

        /**
         * Gives the lookup of a registry. The block sets of NeoForge, such as all blocks, use it, so the lookup of the
         * blocks counts as a tag.
         *
         * @param registryKey the key of the registry
         * @param <E> the type of the entries
         * @return the lookup, or empty if there is none
         */
        @Override
        public <E> Optional<HolderLookup.RegistryLookup<E>> lookup(ResourceKey<? extends Registry<? extends E>> registryKey) {
            if (registryKey.equals(Registries.BLOCK)) {
                this.work.tag(this.blocks());
            }

            return this.access.lookup(registryKey);
        }

        /**
         * @return the registries
         */
        @Override
        public Stream<RegistryEntry<?>> registries() {
            return this.access.registries();
        }

        /**
         * Gives ops with these registries for one value. They look up registries with vanilla's adapter, because NeoForge
         * gives the registries of ops to the codec of a mod only for that adapter. Ops that such a codec makes from them
         * count too.
         *
         * @param ops the ops that do the work
         * @param <V> the type of the values that the ops read
         * @return the ops
         */
        @Override
        public <V> RegistryOps<V> createSerializationContext(DynamicOps<V> ops) {
            this.work.startValue();
            var registries = new LimitedAccess(this.access, this.work, null);
            return new UntrustedOps<>(ops, new HolderLookupAdapter(registries), this.work, registries::blocks, 0);
        }

        /**
         * Compares only the registries, for {@link UntrustedOps#equals(Object)}.
         *
         * @param other the other object
         * @return {@code true} if both give the same registries
         */
        @Override
        public boolean equals(@Nullable Object other) {
            return other instanceof LimitedAccess limited && this.access.equals(limited.access);
        }

        /**
         * @return the hash of the registries
         */
        @Override
        public int hashCode() {
            return this.access.hashCode();
        }

        /**
         * @return the number of blocks of the game
         */
        private int blocks() {
            return this.access.registry(Registries.BLOCK).map(Registry::size).orElse(0);
        }
    }
}
