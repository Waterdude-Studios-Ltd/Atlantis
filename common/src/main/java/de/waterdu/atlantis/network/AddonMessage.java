package de.waterdu.atlantis.network;

/**
 * Marks a record that an addon sends between its server part and its client part. Atlantis encodes the record from its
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
 * click events, hover events and insertions, and keeps its other style, such as color. A selector in it becomes
 * literal text with its pattern, and a score or NBT content becomes empty literal text, which is what a client shows
 * for them without resolving them. They lose their separators, so server code cannot resolve them. A text that
 * expands to much more text than the message holds, such as nested translatable texts that each use their argument
 * twice, makes the message fail. So does a text that nests translatable texts more than 16 levels deep, or siblings and
 * arguments more than 100 levels deep. Each {@link net.minecraft.world.item.ItemStack} in it is validated, so a stack that the client could not have, such as
 * one with too many items, makes the message fail. The same text rules apply to the name, item name, lore, written
 * book pages and inline trim descriptions of the stack, and of the stacks that it holds.
 * A message from the server reaches the client as it was sent.
 * <p>
 * The server limits the time that it takes to decode the messages of one client, and the time of one message. It drops a
 * message above a limit, and a request above it fails with {@link AddonRequestException.Reason#NOT_HANDLED}. Only messages
 * with many item stacks or long texts can reach the limits. A message of a client holds at most 256 item stacks, empty
 * ones included, and the server drops one with more in the same way. The stacks inside a stack, such as in a shulker box,
 * do not count.
 * <p>
 * A {@link de.waterdu.atlantis.util.text.Text} that comes from a message is a
 * {@link de.waterdu.atlantis.util.text.Text.Compiled}, which a configuration or data file keeps with its colors and
 * translatable parts.
 * <p>
 * The ID of the message is {@code <addon id>:<record name in snake case>}, or the value of {@link MessageId}.
 */
public interface AddonMessage {}
