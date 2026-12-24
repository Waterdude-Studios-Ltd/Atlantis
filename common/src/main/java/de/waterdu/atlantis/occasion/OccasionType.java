package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * A kind of {@link Occasion} that Atlantis can build again. Atlantis saves a checkpoint of each occasion of a type in
 * {@code world/atlantis/occasion_checkpoints.json}. After a stop or a crash of the server, or a reload of the addon, it
 * builds the occasion with the factory of the type and resumes the moment that ran, if that moment has an
 * {@link Moment.Builder#onResume(Consumer)}.
 */
public final class OccasionType {

    private static final Map<String, OccasionType> TYPES = new ConcurrentHashMap<>();

    private final String key;
    private final @Nullable String owner;
    private final BiConsumer<Occasion.Builder, CompoundTag> factory;
    private volatile Consumer<ServerPlayer> onSentBack = player -> {};
    private volatile Consumer<Abandoned> onAbandoned = abandoned -> {};

    /**
     * Creates a type. It does not register the type.
     *
     * @param key the key
     * @param owner the ID of the addon that owns the type, or {@code null} if a mod registers it
     * @param factory adds the moments and the callbacks to the builder
     */
    private OccasionType(String key, @Nullable String owner, BiConsumer<Occasion.Builder, CompoundTag> factory) {
        this.key = key;
        this.owner = owner;
        this.factory = factory;
    }

    /**
     * Registers a type. Call it in {@code @Addon.Setup}, not in a static initializer, because a reinitialize does not run
     * that again. The teardown of the addon removes the type.
     *
     * @param key the key, which starts with the ID of the addon, for example {@code my_addon:match}. The checkpoints hold it, so
     *     do not change it.
     * @param factory adds the moments and the callbacks to the builder, and does not call {@link Occasion.Builder#build()}.
     *     It gets the {@link Occasion#data()}, and runs at each {@link #start(CompoundTag)} and each time that Atlantis
     *     builds the occasion again. If it throws then, the occasion ends.
     * @return the type
     * @throws IllegalArgumentException if the key is not valid, or if an addon registers it and it does not start with its ID
     * @throws IllegalStateException if the key is registered
     */
    public static OccasionType register(String key, BiConsumer<Occasion.Builder, CompoundTag> factory) {
        if (key.indexOf(':') < 1 || ResourceLocation.tryParse(key) == null) {
            throw new IllegalArgumentException("The key of an occasion type must look like my_addon:match, not " + key);
        }

        var owner = AddonOwnership.callerAddon();
        if (owner != null && !key.startsWith(owner + ":")) {
            throw new IllegalArgumentException("The key of an occasion type of the addon " + owner + " must start with " + owner + ":, not " + key);
        }

        var type = new OccasionType(key, owner, factory);
        var existing = TYPES.putIfAbsent(key, type);
        if (existing != null) {
            throw new IllegalStateException("The occasion type " + key + " is already registered by " + (existing.owner == null ? "a mod" : "the addon " + existing.owner));
        }

        if (type.owner != null) {
            AddonContext.of(type.owner).record(() -> TYPES.remove(key, type));
        }

        return type;
    }

    /**
     * Finds a registered type.
     *
     * @param key the key, or {@code null}
     * @return the type, or {@code null} if none has the key
     */
    static @Nullable OccasionType find(@Nullable String key) {
        return key == null ? null : TYPES.get(key);
    }

    /**
     * Sets the callback for a player whose saved data is from an occasion of this type that they are no longer in, for
     * example because it could not resume or because it ended after the last save before a crash. The inventory is from the
     * same save, so this is the place to take a kit back. Take only what the occasion gave, because the player can also have
     * items of their own. The player is at the recovery position, or is about to get a place in another occasion. It runs only for
     * players that the occasion moved. It does not run for a member who leaves an occasion that runs: use
     * {@code onPlayerRemoved} for that.
     *
     * @param onSentBack the callback
     * @return this type
     */
    public OccasionType onSentBack(Consumer<ServerPlayer> onSentBack) {
        this.onSentBack = onSentBack;
        return this;
    }

    /**
     * Sets the callback for an occasion of this type that cannot resume, for example to free its arena or to give a fee back.
     * It runs once for each such occasion, after its checkpoint is gone. Look at the moment before you give a fee back: an
     * occasion that stopped after its rewards also ends here.
     *
     * @param onAbandoned gets the state of the occasion
     * @return this type
     */
    public OccasionType onAbandoned(Consumer<Abandoned> onAbandoned) {
        this.onAbandoned = onAbandoned;
        return this;
    }

    /**
     * @return the key of the type
     */
    public String key() {
        return this.key;
    }

    /**
     * Builds an occasion with the factory, registers it and starts its first moment. The occasion is saved before the
     * {@code onStart} of that moment, still without members. If the server crashes in this tick, the occasion does not go on
     * without them but ends with {@link #onAbandoned(Consumer)}, so put into the data what that callback needs. If the
     * {@code onStart} throws, the occasion is removed and the error goes on to the caller.
     *
     * @param data the state of the occasion, which the factory gets now and after a restart. The occasion gets a copy.
     * @return the occasion
     * @throws IllegalStateException if the type is not registered any more
     */
    public Occasion start(CompoundTag data) {
        if (TYPES.get(this.key) != this) {
            throw new IllegalStateException("The occasion type " + this.key + " is not registered any more");
        }

        var occasion = this.build(UUID.randomUUID(), data.copy());
        this.run(() -> OccasionManager.add(occasion));
        OccasionCheckpoints.write(occasion);

        try {
            return this.run(occasion::init);
        } catch (RuntimeException | Error e) {
            OccasionManager.sendBackLater(occasion);
            OccasionManager.drop(occasion);
            OccasionCheckpoints.remove(occasion);
            throw e;
        }
    }

    /**
     * Gives the {@link Occasion#data()} of each occasion of this type that runs, that waits for its members, or that Atlantis
     * builds again soon after a start of the server or a reload of the addon. Look here before you start an occasion that must
     * exist only once, for example in a {@code SERVER_STARTED} listener. If one of these cannot go on, the callback of
     * {@link #onAbandoned(Consumer)} runs later, so start it again there.
     *
     * @return copies of the data
     */
    public List<CompoundTag> existing() {
        var data = new ArrayList<CompoundTag>();
        OccasionManager.collectData(this.key, data);
        OccasionResumes.collectData(this.key, data);
        return data;
    }

    /**
     * Builds an occasion with the factory. It does not register the occasion and runs none of its callbacks.
     *
     * @param uuid the UUID of the occasion
     * @param data the state of the occasion
     * @return the occasion
     */
    Occasion build(UUID uuid, CompoundTag data) {
        var builder = new Occasion.Builder(new Occasion(uuid, this, data));
        return this.run(() -> {
            this.factory.accept(builder, data);
            return builder.occasion();
        });
    }

    /**
     * Runs a task as the addon that owns the type.
     *
     * @param task the task
     * @param <T> the type of the result
     * @return the result
     */
    <T> T run(Supplier<T> task) {
        return this.owner == null ? AddonOwnership.runUnowned(task) : AddonOwnership.runAs(this.owner, task);
    }

    /**
     * Runs the {@link #onSentBack(Consumer)} callback. An error is logged.
     *
     * @param player the player
     */
    void sentBack(ServerPlayer player) {
        this.runSafely("onSentBack", () -> this.onSentBack.accept(player));
    }

    /**
     * Runs the {@link #onAbandoned(Consumer)} callback. An error is logged.
     *
     * @param abandoned the state of the occasion
     */
    void abandoned(Abandoned abandoned) {
        this.runSafely("onAbandoned", () -> this.onAbandoned.accept(abandoned));
    }

    /**
     * Runs a callback as the addon that owns the type, and logs what it throws.
     *
     * @param name the name of the callback
     * @param callback the callback
     */
    private void runSafely(String name, Runnable callback) {
        try {
            this.run(() -> {
                callback.run();
                return null;
            });
        } catch (RuntimeException | LinkageError e) {
            AtlantisLogger.error("The " + name + " callback of the occasion type " + this.key + " failed", e);
        }
    }

    /**
     * @return the key of the type
     */
    @Override
    public String toString() {
        return this.key;
    }

    /**
     * An occasion that cannot resume.
     *
     * @param data the {@link Occasion#data()}
     * @param members the members, who can be offline. The list is empty after a crash in the tick of the start.
     * @param moment the name of the moment that ran, or {@code null} if it has none
     */
    public record Abandoned(CompoundTag data, List<PlayerReference> members, @Nullable String moment) {}
}
