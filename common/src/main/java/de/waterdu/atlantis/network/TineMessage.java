package de.waterdu.atlantis.network;

/**
 * Marks a record that a Tine sends between its server part and its client part. Atlantis encodes the record from its
 * components, so each component must have a supported type: {@code boolean}, a number type or its box,
 * {@link String}, an enum, {@link java.util.UUID}, {@link de.waterdu.atlantis.util.text.Text},
 * {@link net.minecraft.world.item.ItemStack}, {@link net.minecraft.resources.ResourceLocation},
 * {@link net.minecraft.core.BlockPos}, another record, or an {@link java.util.Optional}, {@link java.util.List},
 * {@link java.util.Set} or {@link java.util.Map} of these. A component is never {@code null}: use
 * {@link java.util.Optional} for a value that can be absent.
 * <p>
 * The ID of the message is {@code <tine id>:<record name in snake case>}, or the value of {@link MessageId}.
 */
public interface TineMessage {
}
