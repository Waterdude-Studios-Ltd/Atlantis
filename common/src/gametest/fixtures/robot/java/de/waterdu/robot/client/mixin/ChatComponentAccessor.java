package de.waterdu.robot.client.mixin;

import net.minecraft.client.GuiMessage;
import net.minecraft.client.gui.components.ChatComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * Reads the messages of the chat.
 */
@Mixin(ChatComponent.class)
public interface ChatComponentAccessor {

    /**
     * @return the messages, the newest first
     */
    @Accessor("allMessages")
    List<GuiMessage> robot$allMessages();
}
