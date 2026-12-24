package de.waterdu.robot.client;

import com.google.gson.JsonObject;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;

/**
 * Moves the mouse and presses the buttons and keys, one movement for each client tick, so that the game sees each one by
 * itself. Turning the player to something in the world goes on for as many frames as it needs. Everything runs on the main
 * thread.
 */
final class RobotHands {

    private static final double PIXELS_PER_DEGREE = 1 / 0.15;
    private static final double CLOSE = 2.2;
    private static final Queue<Runnable> MOVEMENTS = new ArrayDeque<>();
    private static Runnable eachFrame = () -> {};

    private RobotHands() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Makes the next movement. Runs after each client tick.
     */
    static void tick() {
        var next = MOVEMENTS.poll();
        if (next != null) {
            next.run();
        }
    }

    /**
     * Goes on with the turn of the player. Runs at each frame in a world.
     */
    static void frame() {
        eachFrame.run();
    }

    /**
     * Clicks one or more times on one position of the open screen.
     *
     * @param spot the position
     * @param button the GLFW button
     * @param times the number of clicks
     * @param done takes the end
     */
    static void click(ScreenReader.Spot spot, int button, int times, CompletableFuture<JsonObject> done) {
        MOVEMENTS.add(() -> RobotInput.moveTo(spot));
        for (var click = 0; click < times; click++) {
            RobotHands.press(button);
        }
        RobotHands.end(done);
    }

    /**
     * Presses a mouse button and releases it at the next tick, where the pointer is.
     *
     * @param button the GLFW button
     */
    private static void press(int button) {
        MOVEMENTS.add(() -> RobotInput.button(button, true));
        MOVEMENTS.add(() -> RobotInput.button(button, false));
    }

    /**
     * Presses and releases a mouse button where the player looks.
     *
     * @param button the GLFW button
     * @param done takes the end
     */
    static void use(int button, CompletableFuture<JsonObject> done) {
        RobotHands.press(button);
        RobotHands.end(done);
    }

    /**
     * Moves the pointer.
     *
     * @param spot the position
     * @param done takes the end
     */
    static void hover(ScreenReader.Spot spot, CompletableFuture<JsonObject> done) {
        MOVEMENTS.add(() -> RobotInput.moveTo(spot));
        RobotHands.end(done);
    }

    /**
     * Presses a key and releases it at the next tick.
     *
     * @param key the GLFW key
     * @param done takes the end
     */
    static void key(int key, CompletableFuture<JsonObject> done) {
        MOVEMENTS.add(() -> RobotInput.key(key, true));
        MOVEMENTS.add(() -> RobotInput.key(key, false));
        RobotHands.end(done);
    }

    /**
     * Presses a key and holds it, or releases it.
     *
     * @param key the GLFW key
     * @param down {@code true} to press it
     * @param done takes the end
     */
    static void hold(int key, boolean down, CompletableFuture<JsonObject> done) {
        MOVEMENTS.add(() -> RobotInput.key(key, down));
        RobotHands.end(done);
    }

    /**
     * Types a text.
     *
     * @param text the text
     * @param done takes the end
     */
    static void type(String text, CompletableFuture<JsonObject> done) {
        MOVEMENTS.add(() -> RobotInput.type(text));
        RobotHands.end(done);
    }

    /**
     * Completes a result one tick after the last movement, so that the game used it.
     *
     * @param done the result
     */
    private static void end(CompletableFuture<JsonObject> done) {
        MOVEMENTS.add(() -> done.complete(new JsonObject()));
    }

    /**
     * Turns the player with the mouse until the crosshair is on a block.
     *
     * @param position the position of the block
     * @param done takes the end
     */
    static void lookAt(BlockPos position, CompletableFuture<JsonObject> done) {
        eachFrame = () -> {
            if (Minecraft.getInstance().hitResult instanceof BlockHitResult hit && hit.getBlockPos().equals(position)) {
                RobotHands.stopTurning(done);
                return;
            }

            RobotHands.turnTo(Vec3.atCenterOf(position));
        };
    }

    /**
     * Turns the player with the mouse until the crosshair is on an entity, and walks to it if it is too far away.
     *
     * @param name the name of the entity
     * @param done takes the end
     */
    static void lookAt(String name, CompletableFuture<JsonObject> done) {
        var forward = RobotInput.key(Minecraft.getInstance().options.keyUp);
        eachFrame = () -> {
            var player = Minecraft.getInstance().player;
            var target = RobotHands.entity(name);
            if (player == null || target == null) {
                return;
            }

            var hits = Minecraft.getInstance().hitResult instanceof EntityHitResult hit && hit.getEntity() == target;
            var walks = !hits && player.distanceTo(target) > CLOSE;
            if (walks != RobotInput.holds(forward)) {
                RobotInput.key(forward, walks);
            }

            if (hits) {
                RobotHands.stopTurning(done);
                return;
            }

            RobotHands.turnTo(target.getBoundingBox().getCenter());
        };
    }

    /**
     * Ends the turn of the player.
     *
     * @param done takes the end
     */
    private static void stopTurning(CompletableFuture<JsonObject> done) {
        eachFrame = () -> {};
        RobotHands.end(done);
    }

    /**
     * Ends every movement that a step left: those that wait, a turn that did not end, and the keys that are down.
     */
    static void letGo() {
        MOVEMENTS.clear();
        eachFrame = () -> {};
        RobotInput.releaseAll();
    }

    /**
     * Ends everything that a scenario left, for the next one: the movements, the open screen, and a camera that is not the
     * player, such as that of an evolution.
     */
    static void startAgain() {
        RobotHands.letGo();
        var minecraft = Minecraft.getInstance();
        var player = minecraft.player;
        if (player == null) {
            return;
        }

        if (minecraft.screen != null) {
            player.closeContainer();
            minecraft.setScreen(null);
        }
        minecraft.setCameraEntity(player);
        minecraft.gui.getChat().clearMessages(true);
    }

    /**
     * Finds the nearest entity with a name.
     *
     * @param name the name
     * @return the entity, or {@code null} if the player sees none
     */
    static @Nullable Entity entity(String name) {
        var minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return null;
        }

        Entity nearest = null;
        for (var entity : minecraft.level.entitiesForRendering()) {
            if (entity != minecraft.player && entity.getName().getString().equals(name) && (nearest == null || minecraft.player.distanceToSqr(entity) < minecraft.player.distanceToSqr(nearest))) {
                nearest = entity;
            }
        }
        return nearest;
    }

    /**
     * Moves the mouse by the distance that turns the player to a position, with the sensitivity of the options.
     *
     * @param position the position
     */
    private static void turnTo(Vec3 position) {
        var minecraft = Minecraft.getInstance();
        var player = minecraft.player;
        if (player == null || minecraft.screen != null) {
            return;
        }

        var way = position.subtract(player.getEyePosition());
        var yaw = Math.toDegrees(Math.atan2(-way.x, way.z));
        var pitch = -Math.toDegrees(Math.atan2(way.y, way.horizontalDistance()));
        var sensitivity = Math.pow(minecraft.options.sensitivity().get() * 0.6 + 0.2, 3) * 8;
        RobotInput.moveBy(Mth.wrapDegrees(yaw - player.getYRot()) * PIXELS_PER_DEGREE / sensitivity, (pitch - player.getXRot()) * PIXELS_PER_DEGREE / sensitivity);
    }
}
