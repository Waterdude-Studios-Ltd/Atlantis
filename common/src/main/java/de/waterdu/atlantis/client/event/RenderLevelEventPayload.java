package de.waterdu.atlantis.client.event;

import com.mojang.blaze3d.vertex.PoseStack;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import org.joml.Matrix4f;

/**
 * Holds the data of {@link UClientEvent#RENDER_LEVEL_AFTER}, which fires each frame after the game draws the level and
 * before it draws the hand of the player. The model-view stack of {@code RenderSystem} is back to identity at this
 * point, so a listener that draws in the level applies {@link #modelView()} itself, for example through
 * {@link #poseStack()}. Do not change the matrices; they are the ones that the game used for the level.
 *
 * @param camera the camera of the frame
 * @param deltaTracker the time since the last tick, for the partial tick
 * @param modelView the model-view matrix of the level, which is the rotation of the camera
 * @param projection the projection matrix of the level
 * @param poseStack an empty pose stack, new for each frame
 */
public record RenderLevelEventPayload(Camera camera, DeltaTracker deltaTracker, Matrix4f modelView, Matrix4f projection, PoseStack poseStack) implements EventPayload {

    /**
     * @return {@link UClientEvent#RENDER_LEVEL_AFTER}
     */
    @Override
    public Key<?> type() {
        return UClientEvent.RENDER_LEVEL_AFTER;
    }
}
