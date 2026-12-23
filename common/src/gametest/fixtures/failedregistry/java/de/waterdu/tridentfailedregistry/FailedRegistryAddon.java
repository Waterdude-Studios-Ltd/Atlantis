package de.waterdu.tridentfailedregistry;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.Addon;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.InteractionResult;

/**
 * The main class of the fixture addon whose setup works, but whose listener of registry injection throws when the
 * levels of a world load. {@code runRefusedRegistryServer} uses it.
 */
@Addon
public final class FailedRegistryAddon {

    /**
     * Prevents instantiation.
     */
    private FailedRegistryAddon() {}

    /**
     * Adds the listener that throws.
     */
    @Addon.Setup
    static void setup() {
        Mods.modLoader().event(UEvent.REGISTRY_INJECT).listen(payload -> {
            if (payload.isForRegistry(Registries.LEVEL_STEM)) {
                throw new IllegalStateException("This listener always fails, a check needs a level that is missing");
            }

            return InteractionResult.PASS;
        });
    }
}
