package de.waterdu.atlantis.util.codec;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import com.mojang.datafixers.util.Either;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;

import java.lang.reflect.Type;
import java.util.Locale;

/**
 * Holds a key that is either a resource key or a tag key. A string key is parsed only when a registry is known.
 *
 * @param <T> the type of the registry entries
 */
public final class ResourceOrTagKey<T> {

    private final String key;
    private ResourceKey<? extends Registry<T>> registry;
    private ResourceKey<T> resourceKey;
    private TagKey<T> tagKey;
    private Either<ResourceKey<T>, TagKey<T>> either;

    /**
     * Creates a key without a registry.
     *
     * @param key a resource location, or a tag location with a {@code #} prefix
     */
    private ResourceOrTagKey(String key) {
        this.key = key;
    }

    /**
     * Creates a key from a resource key. The registry comes from the resource key.
     *
     * @param key the resource key
     */
    private ResourceOrTagKey(ResourceKey<T> key) {
        this(key.location().toString());
        this.registry = ResourceKey.createRegistryKey(key.registry());
        this.resourceKey = key;
        this.createEither();
    }

    /**
     * Creates a key from a tag key. The registry comes from the tag key.
     *
     * @param key the tag key
     */
    private ResourceOrTagKey(TagKey<T> key) {
        this("#" + key.location());
        this.registry = key.registry();
        this.tagKey = key;
        this.createEither();
    }

    /**
     * Call {@link #provideContext} before you read the key.
     *
     * @param key a resource location, or a tag location with a {@code #} prefix
     */
    public static <T> ResourceOrTagKey<T> create(String key) {
        return new ResourceOrTagKey<>(key);
    }

    /**
     * Creates a key from a string and parses it for the registry.
     *
     * @param <T> the type of the registry entries
     * @param key a resource location, or a tag location with a {@code #} prefix
     * @param registry the registry of the key
     * @return the key
     */
    @SuppressWarnings("unchecked")
    public static <T> ResourceOrTagKey<T> create(String key, ResourceKey<? extends Registry<T>> registry) {
        return (ResourceOrTagKey<T>) ResourceOrTagKey.create(key).provideContext((ResourceKey<? extends Registry<Object>>) registry);
    }

    /**
     * Creates a key from a resource key.
     *
     * @param <T> the type of the registry entries
     * @param key the resource key
     * @return the key
     */
    public static <T> ResourceOrTagKey<T> create(ResourceKey<T> key) {
        return new ResourceOrTagKey<>(key);
    }

    /**
     * Creates a key from a tag key.
     *
     * @param <T> the type of the registry entries
     * @param key the tag key
     * @return the key
     */
    public static <T> ResourceOrTagKey<T> create(TagKey<T> key) {
        return new ResourceOrTagKey<>(key);
    }

    /**
     * Does nothing if the key already has a registry.
     */
    public ResourceOrTagKey<T> provideContext(ResourceKey<? extends Registry<T>> registry) {
        if (this.registry == null) {
            this.registry = registry;
            this.parseKey();
            this.either = null;
        }
        return this;
    }

    /**
     * Parses the string key, in lower case, into a tag key if it starts with {@code #}, or into a resource key if not.
     * If the text is not a valid resource location, it logs a warning and the key matches nothing.
     */
    private void parseKey() {
        var tag = this.key.startsWith("#");
        var location = ResourceLocation.tryParse((tag ? this.key.substring(1) : this.key).toLowerCase(Locale.ROOT));
        if (location == null) {
            AtlantisLogger.warn("{} is not a valid {} for the registry {}, so it matches nothing", this.key, tag ? "tag" : "resource location", this.registry.location());
            return;
        }

        if (tag) {
            this.tagKey = TagKey.create(this.registry, location);
        } else {
            this.resourceKey = ResourceKey.create(this.registry, location);
        }
    }

    /**
     * Logs an error if the key has no registry.
     */
    private void checkContextProvided() {
        if (this.registry == null) {
            AtlantisLogger.error("Attempting to access contextless ResourceOrTagKey");
        }
    }

    /**
     * @return null if this is a tag key, if the key is not valid or if no registry is provided
     */
    public ResourceKey<T> asResourceKey() {
        this.checkContextProvided();
        return this.resourceKey;
    }

    /**
     * @return null if this is a resource key, if the key is not valid or if no registry is provided
     */
    public TagKey<T> asTagKey() {
        this.checkContextProvided();
        return this.tagKey;
    }

    /**
     * Gets the key as an either. Logs an error if the key has no registry.
     *
     * @return the resource key on the left, or the tag key on the right
     */
    public Either<ResourceKey<T>, TagKey<T>> asEither() {
        this.checkContextProvided();
        return this.createEither();
    }

    /**
     * {@link #asEither()} without the error log when no registry is provided.
     */
    public Either<ResourceKey<T>, TagKey<T>> asEitherUnsafe() {
        return this.createEither();
    }

    /**
     * Creates the either from the resource key or the tag key, if it does not exist yet. The either is kept only when
     * a key is known, so a call before {@link #provideContext} does not keep an empty result.
     *
     * @return the either
     */
    private Either<ResourceKey<T>, TagKey<T>> createEither() {
        if (this.either != null) {
            return this.either;
        }

        var made = this.resourceKey != null ? Either.<ResourceKey<T>, TagKey<T>>left(this.resourceKey) : Either.<ResourceKey<T>, TagKey<T>>right(this.tagKey);
        if (this.resourceKey != null || this.tagKey != null) {
            this.either = made;
        }

        return made;
    }

    /**
     * Checks if the instance matches this key. The instance is looked up in the registry of this key: a built-in
     * registry, or a registry of the running server.
     *
     * @param instance the registry entry to check
     * @return {@code true} if the instance has the resource key or is in the tag, {@code false} also if the registry
     *     of this key is not known
     */
    @SuppressWarnings("unchecked")
    public boolean is(T instance) {
        this.checkContextProvided();

        if (this.registry == null) {
            return false;
        }

        var registry = (Registry<T>) BuiltInRegistries.REGISTRY.get(this.registry.location());
        if (registry == null) {
            registry = ServerUtils.registryAccess().registry(this.registry).orElse(null);
        }

        if (registry == null) {
            return false;
        }

        return this.is(registry.wrapAsHolder(instance));
    }

    /**
     * Checks if the holder matches this key.
     *
     * @param holder the holder to check, or {@code null}
     * @return {@code true} if the holder has the resource key or is in the tag. {@code false} if the holder is
     *     {@code null}, or if the key is not valid or has no registry.
     */
    public boolean is(Holder<T> holder) {
        if (holder == null || (this.resourceKey == null && this.tagKey == null)) {
            this.checkContextProvided();
            return false;
        }
        return this.asEither().map(holder::is, holder::is);
    }

    /**
     * Converts a {@link ResourceOrTagKey} to and from a JSON string.
     */
    public static class TypeAdapter implements JsonSerializer<ResourceOrTagKey<?>>, JsonDeserializer<ResourceOrTagKey<?>> {

        /**
         * Creates a key without a registry from the JSON string.
         *
         * @param json the JSON string
         * @param typeOfT the type to deserialize to
         * @param context the deserialization context
         * @return the key
         */
        @Override
        public ResourceOrTagKey<?> deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
            return ResourceOrTagKey.create(json.getAsString());
        }

        /**
         * Writes the string form of the key, with a {@code #} prefix for a tag key.
         *
         * @param src the key to serialize
         * @param typeOfSrc the type of the key
         * @param context the serialization context
         * @return the key as a JSON string
         */
        @Override
        public JsonElement serialize(ResourceOrTagKey<?> src, Type typeOfSrc, JsonSerializationContext context) {
            return new JsonPrimitive(src.key);
        }
    }
}

