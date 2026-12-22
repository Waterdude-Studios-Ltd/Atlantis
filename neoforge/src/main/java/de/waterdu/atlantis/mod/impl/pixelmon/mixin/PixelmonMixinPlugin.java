package de.waterdu.atlantis.mod.impl.pixelmon.mixin;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.impl.common.mixin.CallSequence;
import net.neoforged.fml.loading.LoadingModList;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Applies the mixins of {@code atlantis.pixelmon.mixins.json} only if Pixelmon is installed and still has the code that
 * they change. For a Pixelmon version with other code, it logs one warning for each mixin and leaves the class alone, so
 * the game starts.
 */
public final class PixelmonMixinPlugin implements IMixinConfigPlugin {

    private static final String PIXELMON = "pixelmon";
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    /**
     * Creates the plugin. Mixin does this when it reads the config.
     */
    public PixelmonMixinPlugin() {}

    /**
     * Does nothing.
     *
     * @param mixinPackage the mixin package of the config
     */
    @Override
    public void onLoad(String mixinPackage) {}

    /**
     * @return {@code null}, because the config has no reference map
     */
    @Override
    public @Nullable String getRefMapperConfig() {
        return null;
    }

    /**
     * Checks that Pixelmon is installed and that the target makes the calls that the mixin changes.
     *
     * @param targetClassName the name of the class in Pixelmon
     * @param mixinClassName the name of the mixin class
     * @return {@code true} to apply the mixin
     */
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        var mods = LoadingModList.get();
        if (mods == null || mods.getModFileById(PIXELMON) == null) {
            return false;
        }

        var calls = HeldItemPackets.CALLS.get(mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1));
        if (calls != null && PixelmonMixinPlugin.hasCalls(targetClassName, calls)) {
            return true;
        }

        if (WARNED.add(mixinClassName)) {
            AtlantisLogger.warn("This version of Pixelmon changed {}. A cancelled POKEMON_HELD_ITEM_PRE can lose or duplicate items there.", targetClassName);
        }

        return false;
    }

    /**
     * Checks the calls of a held item packet.
     *
     * @param type the name of the class of the packet
     * @param calls the expected calls
     * @return {@code false} if the calls are others, or if the class does not exist or cannot be read
     */
    private static boolean hasCalls(String type, List<String> calls) {
        try {
            var node = MixinService.getService().getBytecodeProvider().getClassNode(type, true);
            return CallSequence.matches(node, HeldItemPackets.HANDLE, HeldItemPackets.MOVES, calls);
        } catch (ClassNotFoundException | IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Does nothing.
     *
     * @param myTargets the targets of this config
     * @param otherTargets the targets of other configs
     */
    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    /**
     * @return {@code null}, because the config lists all mixins
     */
    @Override
    public @Nullable List<String> getMixins() {
        return null;
    }

    /**
     * Does nothing.
     *
     * @param targetClassName the name of the target class
     * @param targetClass the target class
     * @param mixinClassName the name of the mixin class
     * @param mixinInfo the mixin
     */
    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    /**
     * Does nothing.
     *
     * @param targetClassName the name of the target class
     * @param targetClass the target class
     * @param mixinClassName the name of the mixin class
     * @param mixinInfo the mixin
     */
    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
