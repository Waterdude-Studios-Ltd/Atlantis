package de.waterdu.atlantis.util.item;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.java.interfaces.TriConsumer;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;

import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Encodes data components to a store, such as a {@link CompoundTag} or a {@link JsonObject}, and decodes them back.
 * Each component is stored under the ID of its type. The values are encoded with registry ops, so components that
 * refer to a registry, such as enchantments, trims and block predicates, are kept.
 *
 * @param <S> the type of the store
 * @param <V> the type of an encoded value
 * @param ops the ops that encode and decode the values
 * @param constructor creates an empty store
 * @param encoder puts an encoded value in the store under a key: the ID of its type, or {@link #REMOVED} and the ID for a
 *     removed component
 * @param keys gets the keys of the store
 * @param decoder gets the value for a key from the store
 */
public record DataComponentEncoder<S, V>(
        DynamicOps<V> ops, Supplier<S> constructor,
        TriConsumer<String, DataResult<V>, S> encoder,
        Function<S, Set<String>> keys,
        BiFunction<S, String, V> decoder
) {

    /**
     * The prefix of the key of a removed component in a patch.
     */
    public static final String REMOVED = "!";

    public static final DataComponentEncoder<CompoundTag, Tag> TAG = new DataComponentEncoder<>(
            NbtOps.INSTANCE,
            CompoundTag::new,
            (key, value, store) -> store.put(key, value.getOrThrow()),
            CompoundTag::getAllKeys,
            CompoundTag::get
    );

    public static final DataComponentEncoder<JsonObject, JsonElement> JSON = new DataComponentEncoder<>(
            JsonOps.INSTANCE,
            JsonObject::new,
            (key, value, store) -> store.add(key, value.getOrThrow()),
            JsonObject::keySet,
            JsonObject::get
    );

    /**
     * Encodes the components with the registries of the running server. Without a server, components that refer to a
     * registry, such as enchantments, are skipped. See {@link #encode(DataComponentMap, HolderLookup.Provider)}.
     *
     * @param components the components
     * @return the store
     */
    public S encode(DataComponentMap components) {
        return this.encode(components, ServerUtils.registryAccess());
    }

    /**
     * Encodes the components. Components that are not registered or that fail to encode are skipped.
     *
     * @param components the components
     * @param registries the registries that values such as enchantments and trims refer to
     * @return the store
     */
    public S encode(DataComponentMap components, HolderLookup.Provider registries) {
        var ops = registries.createSerializationContext(this.ops);
        var store = this.constructor.get();
        for (var component : components) {
            var key = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(component.type());
            if (key == null) {
                continue;
            }

            try {
                this.encoder.accept(key.toString(), component.encodeValue(ops), store);
            } catch (RuntimeException e) {
                AtlantisLogger.debug("Skipped the component {}, it cannot be encoded: {}", key, e.getMessage());
            }
        }
        return store;
    }

    /**
     * Encodes the changes of a component patch with the registries of the running server. A removed default component
     * is stored as {@code !} followed by its ID, with an empty value.
     *
     * @param patch the patch
     * @return the store
     */
    public S encodePatch(DataComponentPatch patch) {
        return this.encodePatch(patch, ServerUtils.registryAccess());
    }

    /**
     * Encodes the changes of a component patch. A removed default component is stored as {@code !} followed by its
     * ID, with an empty value.
     *
     * @param patch the patch
     * @param registries the registries that values such as enchantments and trims refer to
     * @return the store
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public S encodePatch(DataComponentPatch patch, HolderLookup.Provider registries) {
        var ops = registries.createSerializationContext(this.ops);
        var store = this.constructor.get();
        for (var entry : patch.entrySet()) {
            var key = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(entry.getKey());
            if (key == null) {
                continue;
            }

            if (entry.getValue().isEmpty()) {
                this.encoder.accept(REMOVED + key, DataResult.success(ops.emptyMap()), store);
                continue;
            }

            try {
                var codec = (Codec) entry.getKey().codecOrThrow();
                this.encoder.accept(key.toString(), codec.encodeStart(ops, entry.getValue().get()), store);
            } catch (RuntimeException e) {
                AtlantisLogger.debug("Skipped the component {}, it cannot be encoded: {}", key, e.getMessage());
            }
        }
        return store;
    }

    /**
     * Decodes components with the registries of the running server. See
     * {@link #decode(Object, HolderLookup.Provider)}.
     *
     * @param data the store
     * @return the components
     */
    public DataComponentMap decode(S data) {
        return this.decode(data, ServerUtils.registryAccess());
    }

    /**
     * Decodes components. Keys that are not valid IDs or not registered components, keys of removed components, and
     * values that fail to decode are skipped.
     *
     * @param data the store
     * @param registries the registries that values such as enchantments and trims refer to
     * @return the components
     */
    public DataComponentMap decode(S data, HolderLookup.Provider registries) {
        var builder = DataComponentMap.builder();
        this.forEachValue(data, registries, (type, value) -> setComponent(builder, type, value), type -> {});
        return builder.build();
    }

    /**
     * Decodes a component patch with the registries of the running server. See
     * {@link #decodePatch(Object, HolderLookup.Provider)}.
     *
     * @param data the store
     * @return the patch
     */
    public DataComponentPatch decodePatch(S data) {
        return this.decodePatch(data, ServerUtils.registryAccess());
    }

    /**
     * Decodes a component patch. A key of {@code !} followed by an ID removes that component. A store of the full
     * component map, as older versions wrote, gives a patch that sets each component.
     *
     * @param data the store
     * @param registries the registries that values such as enchantments and trims refer to
     * @return the patch
     */
    public DataComponentPatch decodePatch(S data, HolderLookup.Provider registries) {
        var builder = DataComponentPatch.builder();
        this.forEachValue(data, registries, (type, value) -> setPatchComponent(builder, type, value), builder::remove);
        return builder.build();
    }

    /**
     * Decodes each key of the store and passes it on.
     *
     * @param data the store
     * @param registries the registries that values refer to
     * @param set gets each decoded component
     * @param remove gets each component that the store marks as removed
     */
    private void forEachValue(S data, HolderLookup.Provider registries, BiConsumer<DataComponentType<?>, Object> set, Consumer<DataComponentType<?>> remove) {
        var ops = registries.createSerializationContext(this.ops);
        for (var key : this.keys.apply(data)) {
            var removed = key.startsWith(REMOVED);
            var location = ResourceLocation.tryParse(removed ? key.substring(REMOVED.length()) : key);
            var type = location == null ? null : BuiltInRegistries.DATA_COMPONENT_TYPE.get(location);
            if (type == null) {
                AtlantisLogger.debug("Skipped the component {}, it is not registered", key);
                continue;
            }

            if (removed) {
                remove.accept(type);
                continue;
            }

            try {
                set.accept(type, type.codecOrThrow().decode(ops, this.decoder.apply(data, key)).getOrThrow().getFirst());
            } catch (RuntimeException e) {
                AtlantisLogger.warn("Skipped the component {}, it cannot be decoded: {}", key, e.getMessage());
            }
        }
    }

    /**
     * Sets the component in the patch builder without a type check.
     *
     * @param <T> the type of the component value
     * @param builder the builder to change
     * @param type the component type
     * @param value the decoded value. It must be of the type of the component.
     */
    @SuppressWarnings("unchecked")
    private static <T> void setPatchComponent(DataComponentPatch.Builder builder, DataComponentType<T> type, Object value) {
        builder.set(type, (T) value);
    }

    /**
     * Sets the component in the builder without a type check.
     *
     * @param <T> the type of the component value
     * @param builder the builder to change
     * @param type the component type
     * @param value the decoded value. It must be of the type of the component.
     */
    @SuppressWarnings("unchecked")
    private static <T> void setComponent(DataComponentMap.Builder builder, DataComponentType<T> type, Object value) {
        builder.set(type, (T) value);
    }
}
