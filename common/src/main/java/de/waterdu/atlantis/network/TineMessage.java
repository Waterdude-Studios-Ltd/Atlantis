package de.waterdu.atlantis.network;

/**
 * Marks a record that a Tine sends between its server part and its client part. Atlantis encodes the record from its
 * components, so each component must have a supported type: {@code boolean}, a number type or its box,
 * {@link String}, an enum, {@link java.util.UUID}, {@link de.waterdu.atlantis.util.text.Text},
 * {@link net.minecraft.world.item.ItemStack}, {@link net.minecraft.resources.ResourceLocation},
 * {@link net.minecraft.core.BlockPos}, another record, or an {@link java.util.Optional}, {@link java.util.List},
 * {@link java.util.Set} or {@link java.util.Map} of these. Set elements and map keys can only be {@code boolean}, a
 * number type or its box, {@link String}, {@link java.util.UUID}, an enum or
 * {@link net.minecraft.resources.ResourceLocation}. A component is never {@code null}: use {@link java.util.Optional}
 * for a value that can be absent.
 * <p>
 * The server does not trust a message from a client. Each {@link de.waterdu.atlantis.util.text.Text} in it loses its
 * click events, hover events and insertions, and keeps its other style, such as color. Selector, score and NBT
 * contents in it become literal text, the text that a client shows for them without resolving them, and lose their
 * separators, so server code cannot resolve them. Each
 * {@link net.minecraft.world.item.ItemStack} in it is validated, so a stack that the client could not have, such as
 * one with too many items, makes the message fail. A message from the server reaches the client as it was sent.
 * <p>
 * The ID of the message is {@code <tine id>:<record name in snake case>}, or the value of {@link MessageId}.
 */
public interface TineMessage {
}
