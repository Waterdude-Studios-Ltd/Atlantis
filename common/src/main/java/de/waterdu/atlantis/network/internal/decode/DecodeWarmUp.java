package de.waterdu.atlantis.network.internal.decode;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.network.internal.RecordCodec;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.Text;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Decodes a message with item stacks and texts many times after the first start of a server, on a thread of its own. The
 * first decodes of a JVM take 10 to 50 times longer than later ones, because classes load and the code is not compiled
 * yet. Without this, the first honest messages of a player could go above the time limit of one message.
 */
public final class DecodeWarmUp {

    private static final int ROUNDS = 300;

    private static final int STACKS = 9;

    private static final AtomicBoolean STARTED = new AtomicBoolean();

    /**
     * Prevents instantiation.
     */
    private DecodeWarmUp() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Starts the decodes, once in the life of the JVM.
     *
     * @param access the registries of the server
     */
    public static void start(RegistryAccess access) {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }

        var thread = new Thread(() -> {
            try {
                run(access, ROUNDS);
            } catch (Throwable e) {
                Frames.rethrowIfFatal(e);
                AtlantisLogger.debug("The first decodes of messages did not run: {}", e.toString());
            }
        }, "Atlantis message warm-up");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    /**
     * Decodes the message as a serverbound value.
     *
     * @param access the registries
     * @param rounds how many times
     */
    static void run(RegistryAccess access, int rounds) {
        var codec = RecordCodec.of(Sample.class);
        for (var i = 0; i < rounds; i++) {
            var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), access);
            codec.encode(buffer, sample(i));
            codec.decode(buffer, PacketFlow.SERVERBOUND);
        }
    }

    /**
     * Makes a message. The number changes its texts, because vanilla keeps encoded components in a cache.
     *
     * @param number the number
     * @return the message
     */
    private static Sample sample(int number) {
        var hover = new HoverEvent(HoverEvent.Action.SHOW_ITEM, new HoverEvent.ItemStackInfo(named(new ItemStack(Items.APPLE), Component.literal("Apple"))));
        var text = Component.translatable("chat.type.text", Component.literal("Name " + number).withStyle(style -> style.withColor(0xFFAA00).withHoverEvent(hover)), number);
        var data = new CompoundTag();
        data.putInt("number", number);
        data.putString("name", "Name");
        var stacks = new ArrayList<ItemStack>();
        for (var i = 0; i < STACKS; i++) {
            var lines = new ArrayList<Component>();
            for (var line = 0; line < STACKS; line++) {
                lines.add(Component.literal("Line " + (number * STACKS + i) + " " + line).withStyle(style -> style.withColor(0xAAAAAA)));
            }

            var stack = named(new ItemStack(Items.DIAMOND_SWORD), text);
            stack.set(DataComponents.LORE, new ItemLore(lines));
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
            stacks.add(stack);
        }

        var box = new ItemStack(Items.SHULKER_BOX);
        box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(stacks));
        return new Sample(Text.Compiled.of(text), List.of(box));
    }

    /**
     * Sets the name of a stack.
     *
     * @param stack the stack
     * @param name the name
     * @return the stack
     */
    private static ItemStack named(ItemStack stack, Component name) {
        stack.set(DataComponents.CUSTOM_NAME, name);
        return stack;
    }

    /**
     * The message.
     *
     * @param text a text
     * @param stacks item stacks
     */
    record Sample(Text text, List<ItemStack> stacks) {}
}
