package de.waterdu.atlantis.util.text.adventure;

import net.kyori.adventure.sound.Sound;
import net.minecraft.world.entity.Entity;

/**
 * Emits sounds from an entity. Make one with {@link Adventure#emitter(Entity)}.
 *
 * @param entity the entity that emits the sounds
 */
record EntityEmitter(Entity entity) implements Sound.Emitter {
}
