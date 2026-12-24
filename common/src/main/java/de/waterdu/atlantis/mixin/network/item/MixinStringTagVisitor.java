package de.waterdu.atlantis.mixin.network.item;

import de.waterdu.atlantis.network.internal.decode.ItemPackets;
import net.minecraft.nbt.StringTagVisitor;
import net.minecraft.nbt.Tag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Counts the time to write a tag as text while the stacks of a client are read. If a component is not valid, vanilla writes
 * its whole tag into the text of the exception, and copies the text of each nested tag once for each level around it.
 */
@Mixin(StringTagVisitor.class)
public abstract class MixinStringTagVisitor {

    /**
     * Looks at the time of the decode after the text of each nested tag. If the decode takes too long, this throws, and the
     * tags around it get no text.
     *
     * @param tag the tag
     * @param cir the callback info
     */
    @Inject(method = "visit(Lnet/minecraft/nbt/Tag;)Ljava/lang/String;", at = @At("RETURN"))
    private void atlantis$countText(Tag tag, CallbackInfoReturnable<String> cir) {
        ItemPackets.afterTagText(cir.getReturnValue());
    }
}
