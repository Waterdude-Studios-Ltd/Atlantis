package de.waterdu.robot.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.client.ClientMods;
import de.waterdu.atlantis.client.event.UClientEvent;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.robot.network.Settle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The robot in the client. It reads one JSON object for each line from a socket of this computer, does on the main thread
 * what it says, and answers with one JSON object. A request that fails gets an answer with {@code error}. The system property
 * {@value #PORT} turns it on.
 */
public final class RobotClient {

    private static final String PORT = "atlantis.robot.port";
    private static final long LIMIT_SECONDS = 60;
    private static final byte[] THIS_COMPUTER = {127, 0, 0, 1};
    private static boolean listens;

    private RobotClient() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Listens to the ticks and frames of the client, and opens the socket at the first tick, when the client can answer.
     */
    @Addon.Client
    static void client() {
        var port = Integer.getInteger(PORT, 0);
        if (port == 0) {
            return;
        }

        ClientMods.client().event(UClientEvent.CLIENT_TICK_POST).listen(payload -> {
            RobotHands.tick();
            if (!listens) {
                listens = true;
                Thread.ofPlatform().daemon().name("Robot").start(() -> RobotClient.serve(port));
            }
            return InteractionResult.PASS;
        });
        ClientMods.client().event(UClientEvent.RENDER_HUD).listen(payload -> {
            RobotHands.frame();
            return InteractionResult.PASS;
        });
    }

    /**
     * Answers one runner after the other.
     *
     * @param port the port
     */
    private static void serve(int port) {
        try (var server = new ServerSocket(port, 1, InetAddress.getByAddress(THIS_COMPUTER))) {
            TridentLogger.info("The robot listens on port {}", port);
            while (true) {
                try (var socket = server.accept()) {
                    var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    var out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
                    for (var line = in.readLine(); line != null; line = in.readLine()) {
                        out.println(RobotClient.answer(JsonParser.parseString(line).getAsJsonObject()));
                    }
                } catch (IOException e) {
                    TridentLogger.warn("The robot lost its runner: {}", e.toString());
                }
            }
        } catch (IOException e) {
            TridentLogger.error("The robot cannot listen on port {}: {}", port, e.toString());
        }
    }

    /**
     * Does one request and waits for its end.
     *
     * @param request the request
     * @return the result, or an object with {@code error}
     */
    private static JsonObject answer(JsonObject request) {
        var result = new CompletableFuture<JsonObject>();
        Minecraft.getInstance().execute(() -> {
            try {
                RobotClient.run(request, result);
            } catch (RuntimeException e) {
                result.completeExceptionally(e);
            }
        });

        try {
            return result.get(LIMIT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            Minecraft.getInstance().execute(RobotHands::letGo);
            return RobotClient.error("The robot could not do this in " + LIMIT_SECONDS + " seconds: " + request);
        } catch (Exception e) {
            var cause = e.getCause() == null ? e : e.getCause();
            return RobotClient.error(cause.getMessage() == null ? cause.toString() : cause.getMessage());
        }
    }

    /**
     * Makes the answer to a request that failed.
     *
     * @param message the reason
     * @return the answer
     */
    private static JsonObject error(String message) {
        var error = new JsonObject();
        error.addProperty("error", message);
        return error;
    }

    /**
     * Does one request on the main thread.
     *
     * @param request the request
     * @param result takes the result
     * @throws IllegalStateException if the client cannot do it
     */
    private static void run(JsonObject request, CompletableFuture<JsonObject> result) {
        switch (RobotClient.text(request, "do")) {
            case "state" -> result.complete(RobotEyes.state());
            case "click" -> RobotHands.click(RobotClient.spot(request), 0, request.get("times").getAsInt(), result);
            case "hover" -> RobotHands.hover(RobotClient.spot(request), result);
            case "use" -> RobotHands.use(1, result);
            case "press" -> RobotHands.key(RobotClient.key(request), result);
            case "hold" -> RobotHands.hold(RobotClient.key(request), true, result);
            case "release" -> RobotHands.hold(RobotClient.key(request), false, result);
            case "start again" -> {
                RobotHands.startAgain();
                result.complete(new JsonObject());
            }
            case "type" -> RobotHands.type(RobotClient.text(request, "text"), result);
            case "look at block" -> RobotHands.lookAt(new BlockPos(request.get("x").getAsInt(), request.get("y").getAsInt(), request.get("z").getAsInt()), result);
            case "look at" -> RobotHands.lookAt(RobotClient.text(request, "name"), result);
            case "shows" -> {
                var shown = new JsonObject();
                shown.addProperty("shown", RobotEyes.find(RobotClient.text(request, "thing"), RobotClient.text(request, "of")) != null);
                result.complete(shown);
            }
            case "sees" -> {
                var seen = new JsonObject();
                seen.addProperty("seen", RobotHands.entity(RobotClient.text(request, "name")) != null);
                result.complete(seen);
            }
            case "settle" -> Network.request(new Settle(request.get("millis").getAsLong())).whenComplete((settled, error) -> {
                if (error != null) {
                    result.completeExceptionally(error);
                } else {
                    result.complete(new JsonObject());
                }
            });
            case "screenshot" -> {
                try (var image = Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget())) {
                    image.writeToFile(Path.of(RobotClient.text(request, "file")));
                    result.complete(new JsonObject());
                } catch (IOException e) {
                    result.completeExceptionally(e);
                }
            }
            default -> throw new IllegalStateException("The robot does not know the request " + request);
        }
    }

    /**
     * Finds the position that a request names.
     *
     * @param request the request
     * @return the position
     * @throws IllegalStateException if the screen does not show it
     */
    private static ScreenReader.Spot spot(JsonObject request) {
        var thing = RobotClient.text(request, "thing");
        var of = RobotClient.text(request, "of");
        var spot = RobotEyes.find(thing, of);
        if (spot == null) {
            throw new IllegalStateException("The screen does not show the " + thing + " " + of);
        }
        return spot;
    }

    /**
     * Finds the key that a request names, as a number or by the name of its control.
     *
     * @param request the request
     * @return the GLFW key
     */
    private static int key(JsonObject request) {
        return request.has("key") ? request.get("key").getAsInt() : RobotInput.keyOf(RobotClient.text(request, "control"));
    }

    /**
     * Reads a text of a request.
     *
     * @param request the request
     * @param name the name of the value
     * @return the text
     */
    private static String text(JsonObject request, String name) {
        return request.get(name).getAsString();
    }
}
