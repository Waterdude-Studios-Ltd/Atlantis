package de.waterdu.atlantis.mixin.player;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.file.AtlantisData;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.occasion.OccasionManager;
import de.waterdu.atlantis.occasion.OccasionMark;
import de.waterdu.atlantis.occasion.OccasionMarkHolder;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.Permissions;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.util.entity.PersistentDataHolder;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.interfaces.Lazy;
import de.waterdu.atlantis.util.text.adventure.Audiences;
import net.kyori.adventure.audience.Audience;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Implements the player extensions on the server player, including permission checks. Ends the Atlantis
 * pages of a player that dies or sees the end credits. Writes the mark of an occasion into the data of the player.
 */
@Mixin(value = ServerPlayer.class)
public abstract class MixinServerPlayer extends Player implements OccasionMarkHolder {

    /**
     * @return the {@code containerCounter} field of this player
     */
    @Accessor("containerCounter")
    @Override
    public abstract int getContainerCounter();

    /**
     * Sets the {@code containerCounter} field of this player.
     *
     * @param counter the new container counter
     */
    @Accessor("containerCounter")
    @Override
    public abstract void setContainerCounter(int counter);

    @Unique
    private final Lazy<PlayerReference> atlantis$reference = Lazy.of(() -> PlayerReference.get(this.uuid));

    @Unique
    private @Nullable OccasionMark atlantis$loadedOccasionMark;

    @Shadow
    public ServerGamePacketListenerImpl connection;

    /**
     * Satisfies the constructor of {@link Player}. Mixin does not call it.
     *
     * @param level the level of the player
     * @param pos the position of the player
     * @param yRot the yaw of the player
     * @param gameProfile the game profile of the player
     */
    public MixinServerPlayer(Level level, BlockPos pos, float yRot, GameProfile gameProfile) {
        super(level, pos, yRot, gameProfile);
    }

    /**
     * Gets the reference of this player. The reference is created on the first call.
     *
     * @return the player reference for the UUID of this player
     */
    @Override
    public PlayerReference reference() {
        return this.atlantis$reference.get();
    }

    /**
     * @return the mark that was loaded and that no login used yet, or {@code null} if there is none
     */
    @Override
    public @Nullable OccasionMark atlantis$loadedOccasionMark() {
        return this.atlantis$loadedOccasionMark;
    }

    /**
     * Sets the mark that waits for the login.
     *
     * @param mark the mark, or {@code null} for none
     */
    @Override
    public void atlantis$loadedOccasionMark(@Nullable OccasionMark mark) {
        this.atlantis$loadedOccasionMark = mark;
    }

    /**
     * Gets the Adventure audience of this player.
     *
     * @return the audience for the UUID of this player
     */
    @Override
    public Audience audience() {
        return Audiences.player(this.uuid);
    }

    /**
     * Gives what the client of this player told the server in its hello.
     *
     * @return the info of the client, from {@link Handshake#info(java.util.UUID)}
     */
    @Override
    public ClientInfo client() {
        return Handshake.info(this.uuid);
    }

    /**
     * Opens the page for this player.
     *
     * @param page the page to open
     */
    @Override
    public void openPage(Page page) {
        page.open(this);
    }

    /**
     * Gets the head item of this player from {@link AtlantisData}.
     *
     * @return the head item for the UUID of this player
     */
    @Override
    public ItemStack headItem() {
        return AtlantisData.headItem(this.uuid);
    }

    /**
     * Checks the permission node with {@link Permissions#hasPermission(net.minecraft.world.entity.player.Player, String)}.
     *
     * @param node the permission node
     * @return {@code true} if the player has the node
     */
    @Override
    public boolean hasPermission(String node) {
        return Permissions.hasPermission(this, node);
    }

    /**
     * Checks the permission node with {@link Permissions#check(ServerPlayer, String, PermissionDefault)}.
     *
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return {@code true} if the player has the node
     */
    @Override
    public boolean hasPermission(String node, PermissionDefault fallback) {
        return Permissions.check((ServerPlayer) (Object) this, node, fallback);
    }

    /**
     * Ends the Atlantis pages of the player before the end credits remove the player from its level, so that the close
     * hooks still have the player entity and no page waits during the credits.
     *
     * @param ci the callback info
     */
    @Inject(method = "showEndCredits", at = @At("HEAD"))
    private void atlantis$endPagesBeforeCredits(CallbackInfo ci) {
        AtlantisUI.onPlayerCredits((ServerPlayer) (Object) this);
    }

    /**
     * Closes a draggable Atlantis page of the player before the death drops the inventory, so that the close hooks of the
     * page can still give items back.
     *
     * @param source the cause of the death
     * @param ci the callback info
     */
    @Inject(method = "die", at = @At("HEAD"))
    private void atlantis$closePageAtDeath(DamageSource source, CallbackInfo ci) {
        AtlantisUI.onPlayerDeath((ServerPlayer) (Object) this);
    }

    /**
     * Writes the mark of the occasion that moved this player, so that each save has the mark and the position of the same
     * moment.
     *
     * @param data the data of the player
     * @param ci the callback info
     */
    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void atlantis$saveOccasionMark(CompoundTag data, CallbackInfo ci) {
        OccasionManager.saveMark(this.reference(), this.atlantis$loadedOccasionMark, data);
    }

    /**
     * Keeps the mark of the loaded data, so that a player object that never logs in does not lose it at the next save. A
     * player with a connection logged in already: a mod that gives it old data must not bring back an old mark. Thus, a mod
     * that gives a copy of an offline player a connection before it loads the data drops the mark at the save of the copy.
     *
     * @param data the data of the player
     * @param ci the callback info
     */
    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void atlantis$loadOccasionMark(CompoundTag data, CallbackInfo ci) {
        if (this.connection == null) {
            this.atlantis$loadedOccasionMark = OccasionMark.read(data);
        }
    }

    /**
     * Copies the Atlantis persistent data of the old player object, because vanilla copies only some fields when a
     * player respawns or leaves the End.
     *
     * @param that the old player object
     * @param keepEverything {@code true} if the player leaves the End or keeps the inventory
     * @param ci the callback info
     */
    @Inject(method = "restoreFrom", at = @At("TAIL"))
    private void atlantis$copyPersistentData(ServerPlayer that, boolean keepEverything, CallbackInfo ci) {
        var old = ((PersistentDataHolder) that).atlantis$persistentData();
        var data = ((PersistentDataHolder) this).atlantis$persistentData();
        for (var key : old.getAllKeys()) {
            var value = old.get(key);
            if (value != null) {
                data.put(key, value.copy());
            }
        }
    }
}
