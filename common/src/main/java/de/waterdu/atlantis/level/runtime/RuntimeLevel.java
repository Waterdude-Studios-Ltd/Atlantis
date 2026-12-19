package de.waterdu.atlantis.level.runtime;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.border.BorderChangeListener;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.time.Instant;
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
    private boolean createdFolder;
    private volatile boolean cancelled;
    private boolean teardownRecorded;
    private volatile @Nullable Path trashedTo;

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
     * Checks if the creation of this persistent level made its folder, so that a failed creation deletes it.
     *
     * @return {@code true} if the folder did not exist before the creation
     */
    boolean createdFolder() {
        return this.createdFolder;
    }

    /**
     * Records whether the creation of this persistent level made its folder.
     *
     * @param createdFolder {@code true} if the folder did not exist before the creation
     */
    void setCreatedFolder(boolean createdFolder) {
        this.createdFolder = createdFolder;
    }

    /**
     * Checks if the teardown of the addon that owns this level was recorded when its creation began.
     *
     * @return {@code true} if the teardown is recorded
     */
    boolean teardownRecorded() {
        return this.teardownRecorded;
    }

    /**
     * Records that the teardown of the addon that owns this level is recorded in its context.
     */
    void markTeardownRecorded() {
        this.teardownRecorded = true;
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
     * Gets the listener that links the border of the level to the overworld border.
     *
     * @return the listener, or {@code null} if the level has its own border
     */
    @Nullable BorderChangeListener borderListener() {
        return this.borderListener;
    }

    /**
     * Sets the listener that links the border of the level to the overworld border.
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
