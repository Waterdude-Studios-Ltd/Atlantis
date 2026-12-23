package de.waterdu.atlantis.mod.impl.cobblemon.mixin;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.impl.common.mixin.CallSequence;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Applies the mixins of {@code atlantis.cobblemon.mixins.json} only if Cobblemon is installed and still has the code that
 * they change. For a Cobblemon version with other code, it logs one warning for each mixin and leaves the class alone, so
 * the game starts, and {@code CobblemonHeldItems} still corrects the changes that an Atlantis listener cancels.
 *
 * <p>The plugin sees the code of Cobblemon without the mixins of other mods. If another mod replaced the code, a mixin can
 * have no effect. {@code CobblemonHeldItems} finds that at the first change and calls {@link #warnBypassed}.
 *
 * <p>The plugin reads the bytecode of Cobblemon and loads no class of it. It works on both loaders, because it finds
 * Cobblemon by its main class and not through the mod list of the loader.
 */
public final class CobblemonMixinPlugin implements IMixinConfigPlugin {

    static final String COBBLEMON = "com.cobblemon.mod.common.Cobblemon";
    private static final Set<String> APPLIED = ConcurrentHashMap.newKeySet();
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();
    private @Nullable Map<String, State> states;

    /**
     * Creates the plugin. Mixin does this when it reads the config.
     */
    public CobblemonMixinPlugin() {}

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
     * Checks that Cobblemon is installed and has the code that the mixin changes. The first call checks all mixins, because
     * they share a large class.
     *
     * @param targetClassName the name of the class in Cobblemon
     * @param mixinClassName the name of the mixin class
     * @return {@code true} to apply the mixin
     */
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (this.states == null) {
            this.states = CobblemonMixinPlugin.checkAll(name -> MixinService.getService().getBytecodeProvider().getClassNode(name, true));
        }

        var mixin = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return CobblemonMixinPlugin.accept(targetClassName, mixin, this.states.getOrDefault(mixin, State.CHANGED));
    }

    /**
     * Checks the code of each mixin in {@link HeldItemMethods#CHANGES}, and reads each class once.
     *
     * @param classes reads the classes
     * @return the state of the code for each simple name of a mixin class
     */
    static Map<String, State> checkAll(ClassSource classes) {
        var nodes = new HashMap<String, ClassNode>();
        ClassSource once = name -> {
            var node = nodes.get(name);
            if (node == null) {
                node = classes.read(name);
                nodes.put(name, node);
            }

            return node;
        };

        var states = new HashMap<String, State>();
        HeldItemMethods.CHANGES.forEach((mixin, change) -> states.put(mixin, CobblemonMixinPlugin.check(change, once)));
        return states;
    }

    /**
     * Decides if a mixin applies, and logs one warning for it if Cobblemon has other code.
     *
     * @param target the name of the class in Cobblemon
     * @param mixin the simple name of the mixin class
     * @param state the state of the code
     * @return {@code true} to apply the mixin
     */
    static boolean accept(String target, String mixin, State state) {
        if (state == State.EXPECTED) {
            APPLIED.add(mixin);
        } else if (state == State.CHANGED && WARNED.add(mixin)) {
            var change = HeldItemMethods.CHANGES.get(mixin);
            AtlantisLogger.warn("Atlantis does not know the code of this Cobblemon version for {} ({}). If another mod cancels it, items can be lost or duplicated.", change == null ? mixin : change.action(), target);
        }

        return state == State.EXPECTED;
    }

    /**
     * Logs one warning that another mod replaced the code that a mixin changes, so that the mixin has no effect. For a mixin
     * that is off, {@link #accept} logged a warning already.
     *
     * @param mixin the simple name of the mixin class
     */
    public static void warnBypassed(String mixin) {
        if (APPLIED.remove(mixin)) {
            var change = HeldItemMethods.CHANGES.get(mixin);
            AtlantisLogger.warn("Another mod replaced the code of Cobblemon for {} ({}). If another mod cancels it, items can be lost or duplicated.", change.action(), change.target().owner());
        }
    }

    /**
     * Compares the code of Cobblemon with the code that a mixin needs. Only a class that does not exist can mean that
     * Cobblemon is not installed. A class that cannot be read counts as changed.
     *
     * @param change what the mixin changes
     * @param classes reads the classes
     * @return the state of the code
     */
    static State check(HeldItemMethods.Change change, ClassSource classes) {
        try {
            for (var method : change.methods()) {
                if (!CallSequence.matches(classes.read(method.owner()), method.signature(), HeldItemMethods.WATCHED, method.calls(), HeldItemMethods::toMojang)) {
                    return State.CHANGED;
                }
            }

            return State.EXPECTED;
        } catch (ClassNotFoundException e) {
            return CobblemonMixinPlugin.isInstalled(classes) ? State.CHANGED : State.ABSENT;
        } catch (IOException | RuntimeException e) {
            return State.CHANGED;
        }
    }

    /**
     * Checks if Cobblemon is installed.
     *
     * @param classes reads the classes
     * @return {@code false} if the main class of Cobblemon does not exist
     */
    private static boolean isInstalled(ClassSource classes) {
        try {
            classes.read(COBBLEMON);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        } catch (IOException | RuntimeException e) {
            return true;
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

    /**
     * What the code of Cobblemon is for a mixin.
     */
    enum State {

        /**
         * The methods make the calls that the mixin needs.
         */
        EXPECTED,

        /**
         * Cobblemon is installed, but a class is gone or cannot be read, or a method makes other calls.
         */
        CHANGED,

        /**
         * Cobblemon is not installed.
         */
        ABSENT,
    }

    /**
     * Reads the bytecode of classes without loading them.
     */
    @FunctionalInterface
    interface ClassSource {

        /**
         * Reads a class.
         *
         * @param name the name of the class, with dots
         * @return the class
         * @throws ClassNotFoundException if the class does not exist
         * @throws IOException if the class cannot be read
         */
        ClassNode read(String name) throws ClassNotFoundException, IOException;
    }
}
