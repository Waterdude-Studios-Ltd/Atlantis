package de.waterdu.atlantis.mixin.player;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.file.AtlantisData;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.internal.Handshake;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.Permissions;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.util.entity.PersistentDataHolder;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.interfaces.Lazy;
import de.waterdu.atlantis.util.text.adventure.Audiences;
import net.kyori.adventure.audience.Audience;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Implements the player extensions on the server player, including permission checks.
 */
@Mixin(value = ServerPlayer.class)
public abstract class MixinServerPlayer extends Player {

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
