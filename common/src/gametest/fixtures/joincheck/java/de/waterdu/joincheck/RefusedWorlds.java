package de.waterdu.joincheck;

import de.waterdu.atlantis.trident.TridentLogger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.OptimizeWorldScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Checks in single player that no world opens while an addon is incomplete and
 * {@code atlantis.trident.requireAllAddons} is on. The join check runner puts a broken addon jar and the world
 * {@value #SAVED_WORLD} into the game folder. Each call of {@link #next} runs one check on the title screen. After the
 * last one, the property is {@code false}, so that the same client can open a world.
 */
final class RefusedWorlds {

    private static final String PROPERTY = "atlantis.trident.requireAllAddons";
    private static final String SAVED_WORLD = "refused";
    private static final String LOADED_WORLD = "refused_loaded";

    private final Verdict verdict;
    private final Consumer<CreateWorldScreen> create;
    private int check;
    private boolean waiting;

    /**
     * Creates the checks.
     *
     * @param verdict the verdict of the client side
     * @param create fills in the screen of a new world and presses its create button
     */
    RefusedWorlds(Verdict verdict, Consumer<CreateWorldScreen> create) {
        this.verdict = verdict;
        this.create = create;
    }

    /**
     * Runs the next check. Call it only on the title screen.
     *
     * @param minecraft the client
     * @return {@code true} if every check ran, so that the check that called can open its world
     */
    boolean next(Minecraft minecraft) {
        if (this.waiting) {
            return false;
        }

        System.setProperty(PROPERTY, "true");
        try {
            switch (this.check++) {
                case 0 -> this.savedWorld(minecraft);
                case 1 -> this.newWorld(minecraft);
                case 2 -> this.optimize(minecraft);
                case 3 -> this.loadedWorld(minecraft);
                default -> {
                    System.setProperty(PROPERTY, "false");
                    return true;
                }
            }
        } catch (IOException | RuntimeException e) {
            TridentLogger.error("A check of a refused world failed", e);
            this.verdict.failWaiting(e.toString());
        }

        return false;
    }

    /**
     * Opens the saved world as the list of worlds and quick play do.
     *
     * @param minecraft the client
     * @throws IOException if the folder of the world cannot be read
     */
    private void savedWorld(Minecraft minecraft) throws IOException {
        var before = RefusedWorlds.files(minecraft, SAVED_WORLD);
        var back = new boolean[1];
        minecraft.createWorldOpenFlows().openWorld(SAVED_WORLD, () -> {
            back[0] = true;
            minecraft.setScreen(new TitleScreen());
        });

        var refused = RefusedWorlds.pressBack(minecraft);
        var after = RefusedWorlds.files(minecraft, SAVED_WORLD);
        this.verdict.record(Steps.SAVED_WORLD_REFUSED, refused && back[0] && !before.isEmpty() && after.equals(before),
                "Refused: " + refused + ", went back: " + back[0] + ", files before: " + before + ", files after: " + after);
    }

    /**
     * Creates a world on the screen of a new world.
     *
     * @param minecraft the client
     * @throws IOException if the folder of the worlds cannot be read
     */
    private void newWorld(Minecraft minecraft) throws IOException {
        var before = RefusedWorlds.files(minecraft, "");
        CreateWorldScreen.openFresh(minecraft, new TitleScreen());
        if (minecraft.screen instanceof CreateWorldScreen screen) {
            this.create.accept(screen);
        }

        var refused = RefusedWorlds.pressBack(minecraft);
        var back = minecraft.screen instanceof TitleScreen;
        var after = RefusedWorlds.files(minecraft, "");
        this.verdict.record(Steps.NEW_WORLD_REFUSED, refused && back && after.equals(before),
                "Refused: " + refused + ", went back: " + back + ", worlds before: " + before + ", worlds after: " + after);
    }

    /**
     * Opens Optimize World. The screen comes one step later than the return, so the result does too.
     *
     * @param minecraft the client
     * @throws IOException if the folder of the world cannot be opened
     */
    private void optimize(Minecraft minecraft) throws IOException {
        var data = minecraft.getLevelSource().getLevelPath(SAVED_WORLD).resolve("level.dat");
        var before = Files.readString(data);
        var access = minecraft.getLevelSource().createAccess(SAVED_WORLD);
        minecraft.setScreen(OptimizeWorldScreen.create(minecraft, ignored -> {
            access.safeClose();
            minecraft.setScreen(new TitleScreen());
        }, minecraft.getFixerUpper(), access, false));

        this.waiting = true;
        minecraft.tell(() -> {
            this.waiting = false;
            var refused = RefusedWorlds.pressBack(minecraft);
            var unlocked = RefusedWorlds.isUnlocked(minecraft, SAVED_WORLD);
            String after;
            try {
                after = Files.readString(data);
            } catch (IOException e) {
                after = e.toString();
            }

            this.verdict.record(Steps.OPTIMIZE_REFUSED, refused && unlocked && after.equals(before), "Refused: " + refused + ", unlocked: " + unlocked + ", level.dat: " + after);
        });
    }

    /**
     * Loads a new world with the property off and turns it on during the load, so that only the check right before the
     * start of the integrated server can refuse it.
     *
     * @param minecraft the client
     */
    private void loadedWorld(Minecraft minecraft) {
        System.setProperty(PROPERTY, "false");
        var settings = new LevelSettings(LOADED_WORLD, GameType.CREATIVE, false, Difficulty.PEACEFUL, true, new GameRules(), WorldDataConfiguration.DEFAULT);
        minecraft.createWorldOpenFlows().createFreshLevel(LOADED_WORLD, settings, new WorldOptions(0L, false, false), registries -> {
            System.setProperty(PROPERTY, "true");
            return registries.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions();
        }, new TitleScreen());

        var refused = RefusedWorlds.pressBack(minecraft);
        var back = minecraft.screen instanceof TitleScreen;
        var started = minecraft.getSingleplayerServer() != null;
        var written = Files.exists(minecraft.getLevelSource().getLevelPath(LOADED_WORLD).resolve("level.dat"));
        var unlocked = RefusedWorlds.isUnlocked(minecraft, LOADED_WORLD);
        this.verdict.record(Steps.LOADED_WORLD_REFUSED, refused && back && !started && !written && unlocked,
                "Refused: " + refused + ", went back: " + back + ", server started: " + started + ", level.dat written: " + written + ", unlocked: " + unlocked);
    }

    /**
     * Presses the button of the screen that tells why a world does not open.
     *
     * @param minecraft the client
     * @return {@code true} if the client showed that screen
     */
    private static boolean pressBack(Minecraft minecraft) {
        if (!(minecraft.screen instanceof AlertScreen screen)) {
            return false;
        }

        for (var child : screen.children()) {
            if (child instanceof Button button) {
                button.onPress();
                return true;
            }
        }

        return false;
    }

    /**
     * Checks that nothing holds the lock of a world.
     *
     * @param minecraft the client
     * @param world the folder name of the world
     * @return {@code true} if the folder of the world can be opened
     */
    private static boolean isUnlocked(Minecraft minecraft, String world) {
        try (var access = minecraft.getLevelSource().createAccess(world)) {
            return true;
        } catch (IOException | OverlappingFileLockException e) {
            return false;
        }
    }

    /**
     * Lists the entries of a folder of the worlds.
     *
     * @param minecraft the client
     * @param folder the folder name of a world, or an empty text for the folder of all worlds
     * @return the names, sorted
     * @throws IOException if the folder cannot be read
     */
    private static List<String> files(Minecraft minecraft, String folder) throws IOException {
        try (var files = Files.list(minecraft.getLevelSource().getLevelPath(folder))) {
            return new ArrayList<>(files.map(Path::getFileName).map(Path::toString).sorted().toList());
        }
    }
}
