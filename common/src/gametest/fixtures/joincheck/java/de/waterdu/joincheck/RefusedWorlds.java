package de.waterdu.joincheck;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.trident.WorldGuard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.OptimizeWorldScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.RegistryLayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.PrimaryLevelData;

import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private static final String OPTIMIZED_WORLD = "refused_optimized";
    private static final String BROKEN_ADDON = "atlantis/trident/broken.jar";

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
                case 2 -> this.optimize(minecraft, SAVED_WORLD, Steps.OPTIMIZE_REFUSED);
                case 3 -> this.loadedWorld(minecraft);
                case 4 -> this.optimizeAfterRegistries(minecraft);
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
     * Opens Optimize World. The screen comes one step later than the return, so the result does too. The next check waits
     * from the start, because the load of the world runs waiting tasks of the client while the title screen is open.
     *
     * @param minecraft the client
     * @param world the folder name of the world
     * @param step the step that gets the result
     * @throws IOException if the folder of the world cannot be opened
     */
    private void optimize(Minecraft minecraft, String world, String step) throws IOException {
        var data = minecraft.getLevelSource().getLevelPath(world).resolve("level.dat");
        var before = Files.readAllBytes(data);
        var access = minecraft.getLevelSource().createAccess(world);
        this.waiting = true;
        minecraft.setScreen(OptimizeWorldScreen.create(minecraft, ignored -> {
            access.safeClose();
            minecraft.setScreen(new TitleScreen());
        }, minecraft.getFixerUpper(), access, false));

        minecraft.tell(() -> {
            this.waiting = false;
            var refused = RefusedWorlds.pressBack(minecraft);
            var back = minecraft.screen instanceof TitleScreen;
            var unlocked = RefusedWorlds.isUnlocked(minecraft, world);
            String after;
            try {
                after = Arrays.equals(before, Files.readAllBytes(data)) ? "same" : "changed";
            } catch (IOException e) {
                after = e.toString();
            }

            this.verdict.record(step, refused && back && unlocked && after.equals("same"),
                    "Refused: " + refused + ", went back: " + back + ", unlocked: " + unlocked + ", level.dat: " + after);
        });
    }

    /**
     * Opens Optimize World on a world that loads. The broken addon is deleted, so that no addon counts before the load, and
     * a listener of this addon throws when the level stems load, so that only the check after the load can refuse the world.
     *
     * @param minecraft the client
     * @throws IOException if the world cannot be saved or opened, or the broken addon cannot be deleted
     */
    private void optimizeAfterRegistries(Minecraft minecraft) throws IOException {
        RefusedWorlds.saveWorld(minecraft);
        Files.delete(Mods.modLoader().configDir().resolve(BROKEN_ADDON));

        var fails = new AtomicBoolean(true);
        Mods.modLoader().event(UEvent.REGISTRY_INJECT).listen(payload -> {
            if (fails.get() && payload.isForRegistry(Registries.LEVEL_STEM)) {
                throw new IllegalStateException("The join check fails this listener on purpose");
            }
            return InteractionResult.PASS;
        });

        if (WorldGuard.beforeWorld() != null) {
            this.verdict.record(Steps.OPTIMIZE_LOADED_REFUSED, false, "An addon is incomplete before the registries load: " + WorldGuard.problems());
            return;
        }

        this.optimize(minecraft, OPTIMIZED_WORLD, Steps.OPTIMIZE_LOADED_REFUSED);
        fails.set(false);
    }

    /**
     * Writes {@code level.dat} of the world {@value #OPTIMIZED_WORLD} with the data of the screen of a new world, as its
     * create button does, but starts no server.
     *
     * @param minecraft the client
     * @throws IOException if the folder of the world cannot be opened
     */
    private static void saveWorld(Minecraft minecraft) throws IOException {
        CreateWorldScreen.openFresh(minecraft, new TitleScreen());
        if (!(minecraft.screen instanceof CreateWorldScreen screen)) {
            throw new IllegalStateException("The screen of a new world did not open");
        }

        var context = screen.getUiState().getSettings();
        var dimensions = context.selectedDimensions().bake(context.datapackDimensions());
        var registries = context.worldgenRegistries().replaceFrom(RegistryLayer.DIMENSIONS, dimensions.dimensionsRegistryAccess()).compositeAccess();
        var data = new PrimaryLevelData(RefusedWorlds.settings(OPTIMIZED_WORLD), context.options(), dimensions.specialWorldProperty(), dimensions.lifecycle());
        try (var access = minecraft.getLevelSource().createAccess(OPTIMIZED_WORLD)) {
            access.saveDataTag(registries, data);
        }

        screen.popScreen();
    }

    /**
     * Makes the settings of a creative world.
     *
     * @param world the name of the world
     * @return the settings
     */
    private static LevelSettings settings(String world) {
        return new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL, true, new GameRules(), WorldDataConfiguration.DEFAULT);
    }

    /**
     * Loads a new world with the property off and turns it on during the load, so that only the check right before the
     * start of the integrated server can refuse it.
     *
     * @param minecraft the client
     */
    private void loadedWorld(Minecraft minecraft) {
        System.setProperty(PROPERTY, "false");
        minecraft.createWorldOpenFlows().createFreshLevel(LOADED_WORLD, RefusedWorlds.settings(LOADED_WORLD), new WorldOptions(0L, false, false), registries -> {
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
