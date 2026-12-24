package de.waterdu.atlantis.mixin.level.storage;

import com.mojang.serialization.Dynamic;
import de.waterdu.atlantis.level.level.AtlantisLevelStems;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.WorldData;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

/**
 * Opens the saved level stems of a world in {@link AtlantisLevelStems} when its {@code level.dat} is read, and saves
 * them before its {@code level.dat} is written, so that a crash cannot leave a level stem without a record. Every path
 * that bakes the saved dimensions of a world reads {@code level.dat} first: the load of a world on the client, the
 * Re-Create of a world, the dedicated server and the world tools.
 * <p>
 * Pinned to 1.21.1: the private {@code getDataTag(boolean)} serves {@code getDataTag()} and
 * {@code getDataTagFallback()}, and has one return. It is the same in the merged 1.21.1 jar and in NeoForge 21.1.100
 * and 21.1.265. Every write of {@code level.dat} with the level stems of the world goes through
 * {@code saveDataTag(RegistryAccess, WorldData, CompoundTag)}: at the start of a server, before the Create World screen
 * opens the new world, at each save and in the world tools.
 */
@Mixin(LevelStorageSource.LevelStorageAccess.class)
public abstract class MixinLevelStorageAccess {

    /**
     * Opens the saved level stems of the world after its {@code level.dat} was read.
     *
     * @param useFallback {@code true} if the old data file was read
     * @param cir the callback info, with the data of {@code level.dat}
     */
    @Inject(method = "getDataTag(Z)Lcom/mojang/serialization/Dynamic;", at = @At("RETURN"), allow = 1)
    private void atlantis$openSavedLevelStems(boolean useFallback, CallbackInfoReturnable<Dynamic<?>> cir) {
        AtlantisLevelStems.openWorld(((LevelStorageSource.LevelStorageAccess) (Object) this).getLevelDirectory().path());
    }

    /**
     * Saves the recorded level stems of the world before {@code level.dat} gets them.
     *
     * @param registries the registries whose level stems {@code level.dat} gets
     * @param worldData the data of the world
     * @param playerData the data of the player of a single-player world, or {@code null}
     * @param ci the callback info
     */
    @Inject(method = "saveDataTag(Lnet/minecraft/core/RegistryAccess;Lnet/minecraft/world/level/storage/WorldData;Lnet/minecraft/nbt/CompoundTag;)V", at = @At("HEAD"))
    private void atlantis$saveLevelStems(RegistryAccess registries, WorldData worldData, @Nullable CompoundTag playerData, CallbackInfo ci) {
        var stems = registries.registry(Registries.LEVEL_STEM).map(Registry::registryKeySet).orElse(Set.of());
        AtlantisLevelStems.save(((LevelStorageSource.LevelStorageAccess) (Object) this).getLevelDirectory().path(), stems);
    }
}
