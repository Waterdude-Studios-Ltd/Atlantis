package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.level.runtime.spec.RemoveOptions;
import de.waterdu.atlantis.level.runtime.spec.RemoveReason;
import de.waterdu.atlantis.level.runtime.spec.RuntimeLevelSpec;
import de.waterdu.atlantis.trident.AddonContext;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.border.BorderChangeListener;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * A level that {@link RuntimeLevels} created while the server runs. Only the server thread changes it.
 */
public final class RuntimeLevel {

    private final RuntimeLevelSpec spec;
    private final String owner;
    private final @Nullable String addonOwner;
    private final Instant created;
    private @Nullable Instant expiresAt;
    private volatile RuntimeLevelState state = RuntimeLevelState.PREPARING;

    private @Nullable Path directory;
    private @Nullable Path temporaryRoot;
    private @Nullable LevelStorageSource.LevelStorageAccess temporaryAccess;
    private @Nullable ServerLevel level;
    private @Nullable BorderChangeListener borderListener;
    private @Nullable RemoveReason removeReason;
    private RemoveOptions removeOptions = RemoveOptions.defaults();
    private @Nullable CompletableFuture<Void> removal;
    private int drainTicks;
    private boolean createdFiles;
    private volatile boolean cancelled;
    private volatile @Nullable Runnable teardown;
    private final Set<UUID> evacuationFailures = new HashSet<>();
    private final CompletableFuture<Void> failed = new CompletableFuture<>();
    private volatile @Nullable Path trashedTo;
    private volatile List<String> keptFiles = List.of();

    /**
     * Creates the handle in the {@link RuntimeLevelState#PREPARING} state.
     *
     * @param spec the spec of the level
     * @param owner the ID of the mod or addon that owns the level
     * @param addonOwner the ID of the addon that owns the level, or {@code null} if a mod owns it
     */
    RuntimeLevel(RuntimeLevelSpec spec, String owner, @Nullable String addonOwner) {
        this.spec = spec;
        this.owner = owner;
        this.addonOwner = addonOwner;
        this.created = Instant.now();
        this.expiresAt = spec.expiresAt(this.created);
    }

    /**
     * Gets the level key.
     *
     * @return the level key
     */
    public ResourceKey<Level> key() {
        return this.spec.key();
    }

    /**
     * Gets the spec that the level was created from.
     *
     * @return the spec
     */
    public RuntimeLevelSpec spec() {
        return this.spec;
    }

    /**
     * Gets the owner of the level.
     *
     * @return the ID of the mod or addon that owns the level
     */
    public String owner() {
        return this.owner;
    }

    /**
     * Gets the addon that owns the level.
     *
     * @return the ID of the addon, or {@code null} if a mod owns the level
     */
    public @Nullable String addonOwner() {
        return this.addonOwner;
    }

    /**
     * Gets the time when the level was requested.
     *
     * @return the time of the request
     */
    public Instant created() {
        return this.created;
    }

    /**
     * Gets the time when the level expires.
     *
     * @return the time of expiry, or {@code null} if the level does not expire
     */
    public @Nullable Instant expiresAt() {
        return this.expiresAt;
    }

    /**
     * Replaces the time of expiry with the stored time of an earlier creation of the same persistent level, so that
     * the expiry counts from the first creation and goes on while the server is stopped.
     *
     * @param expiresAt the stored time of expiry
     */
    void inheritExpiry(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    /**
     * Checks if the creation of this persistent level made all of its files, so that a failed creation deletes them.
     *
     * @return {@code true} if the level had no files before the creation
     */
    boolean createdFiles() {
        return this.createdFiles;
    }

    /**
     * Records whether the creation of this persistent level makes all of its files.
     *
     * @param createdFiles {@code true} if the level had no files before the creation
     */
    void setCreatedFiles(boolean createdFiles) {
        this.createdFiles = createdFiles;
    }

    /**
     * Records an action in the context of the addon that owns this level, which runs when the addon is torn down. It
     * does nothing if a mod owns the level, or if an action is recorded already.
     *
     * @param action the action
     */
    void recordTeardown(Runnable action) {
        if (this.addonOwner == null || this.teardown != null) {
            return;
        }

        this.teardown = action;
        AddonContext.of(this.addonOwner).record(action);
    }

    /**
     * Forgets the action of {@link #recordTeardown(Runnable)}, because the level ended or no longer depends on its
     * addon, so that the context does not keep the level in memory.
     */
    void forgetTeardown() {
        var action = this.teardown;
        var context = this.addonOwner == null ? null : AddonContext.find(this.addonOwner);
        if (action != null && context != null) {
            context.forget(action);
        }
    }

    /**
     * Records that a player could not be moved out of this level.
     *
     * @param player the UUID of the player
     * @return {@code true} if this is the first failure for the player
     */
    boolean markEvacuationFailed(UUID player) {
        return this.evacuationFailures.add(player);
    }

    /**
     * Runs an action when the creation of this level has failed and its key is free again.
     *
     * @param action the action, which runs on the thread that ends the creation
     */
    void whenFailed(Runnable action) {
        this.failed.thenRun(action);
    }

    /**
     * Tells the actions of {@link #whenFailed(Runnable)} that the creation has failed.
     */
    void markFailed() {
        this.failed.complete(null);
    }

    /**
     * Cancels a creation that has not finished, for example because its addon was torn down.
     */
    void cancel() {
        this.cancelled = true;
    }

    /**
     * Checks if the creation was cancelled.
     *
     * @return {@code true} if the creation was cancelled
     */
    boolean isCancelled() {
        return this.cancelled;
    }

    /**
     * Gets the folder in the trash that the files of this level were moved to when it was removed.
     *
     * @return the folder in the trash, or {@code null} if the files were not moved to the trash
     */
    public @Nullable Path trashedTo() {
        return this.trashedTo;
    }

    /**
     * Records the folder in the trash that the files of this level were moved to.
     *
     * @param trashedTo the folder in the trash, or {@code null} if the move failed
     */
    void setTrashedTo(@Nullable Path trashedTo) {
        this.trashedTo = trashedTo;
    }

    /**
     * Gets what stayed in the folder of this level when its files moved to the trash.
     *
     * @return the relative paths of the files and folders of other levels and of unknown files
     */
    List<String> keptFiles() {
        return this.keptFiles;
    }

    /**
     * Records what stayed in the folder of this level when its files moved to the trash.
     *
     * @param keptFiles the relative paths
     */
    void setKeptFiles(List<String> keptFiles) {
        this.keptFiles = keptFiles;
    }

    /**
     * Gets the current state.
     *
     * @return the state
     */
    public RuntimeLevelState state() {
        return this.state;
    }

    /**
     * Gets the server level.
     *
     * @return the server level while the level is loaded, otherwise {@code null}
     */
    public @Nullable ServerLevel level() {
        return this.state.isLoaded() ? this.level : null;
    }

    /**
     * Gets the folder that holds the region, entity, POI and data folders of the level.
     *
     * @return the folder, or {@code null} before it is prepared
     */
    public @Nullable Path directory() {
        return this.directory;
    }

    /**
     * Gets the reason of the removal.
     *
     * @return the reason, or {@code null} if the level is not being removed
     */
    public @Nullable RemoveReason removeReason() {
        return this.removeReason;
    }

    /**
     * Sets the state.
     *
     * @param state the new state
     */
    void setState(RuntimeLevelState state) {
        this.state = state;
    }

    /**
     * Sets the folder of the level data.
     *
     * @param directory the folder of the level data
     */
    void setDirectory(Path directory) {
        this.directory = directory;
    }

    /**
     * Gets the temporary root folder of a level that is not persistent.
     *
     * @return the folder that is deleted with the level, or {@code null} for a persistent level
     */
    @Nullable Path temporaryRoot() {
        return this.temporaryRoot;
    }

    /**
     * Gets the storage access of a level that is not persistent.
     *
     * @return the storage access, or {@code null} for a persistent level
     */
    LevelStorageSource.@Nullable LevelStorageAccess temporaryAccess() {
        return this.temporaryAccess;
    }

    /**
     * Sets the temporary root folder and its storage access.
     *
     * @param root the folder that is deleted with the level
     * @param access the storage access that holds the lock of the folder
     */
    void setTemporaryStorage(Path root, LevelStorageSource.LevelStorageAccess access) {
        this.temporaryRoot = root;
        this.temporaryAccess = access;
    }

    /**
     * Gets the server level whatever the state is.
     *
     * @return the server level, or {@code null} before it is built
     */
    @Nullable ServerLevel serverLevel() {
        return this.level;
    }

    /**
     * Sets the server level.
     *
     * @param level the server level
     */
    void setServerLevel(@Nullable ServerLevel level) {
        this.level = level;
    }

    /**
     * Gets the listener on the overworld border. It links the border of the level to that border, or sends the own
     * border of the level again.
     *
     * @return the listener, or {@code null} before the level is built
     */
    @Nullable BorderChangeListener borderListener() {
        return this.borderListener;
    }

    /**
     * Sets the listener on the overworld border.
     *
     * @param borderListener the listener, or {@code null}
     */
    void setBorderListener(@Nullable BorderChangeListener borderListener) {
        this.borderListener = borderListener;
    }

    /**
     * Starts the removal with a reason.
     *
     * @param reason the reason of the removal
     * @param options the options of the removal
     * @param removal the future that completes when the level is removed
     */
    void startRemoval(RemoveReason reason, RemoveOptions options, CompletableFuture<Void> removal) {
        this.removeReason = reason;
        this.removeOptions = options;
        this.removal = removal;
        this.drainTicks = 0;
    }

    /**
     * Gets the options of the removal.
     *
     * @return the options of the removal
     */
    RemoveOptions removeOptions() {
        return this.removeOptions;
    }

    /**
     * Gets the future of the removal.
     *
     * @return the future, or {@code null} if the level is not being removed
     */
    @Nullable CompletableFuture<Void> removal() {
        return this.removal;
    }

    /**
     * Counts one more tick of draining.
     *
     * @return the number of ticks the level has drained
     */
    int tickDrain() {
        return ++this.drainTicks;
    }

    /**
     * Describes the level for logs.
     *
     * @return {@code RuntimeLevel[}, the key, the storage mode and the state, then {@code ]}
     */
    @Override
    public String toString() {
        return "RuntimeLevel[" + this.key().location() + ", " + this.spec.storage() + ", " + this.state + "]";
    }
}
