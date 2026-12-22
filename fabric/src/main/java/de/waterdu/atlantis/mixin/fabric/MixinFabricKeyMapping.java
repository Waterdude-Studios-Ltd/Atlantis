package de.waterdu.atlantis.mixin.fabric;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/**
 * Gives the mappings of the game, so that the client delegate can take a mapping out again when Fabric API refuses
 * it. The constructor of {@link KeyMapping} adds each mapping to this map.
 */
@Mixin(KeyMapping.class)
public interface MixinFabricKeyMapping {

    /**
     * @return the live map of the mappings of the game, by name
     */
    @Accessor("ALL")
    static Map<String, KeyMapping> atlantis$all() {
        throw new AssertionError();
    }
}
