package de.waterdu.atlantis.level.level;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfigFinder;
import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.permission.Permissions;
import de.waterdu.atlantis.util.text.MessageUtils;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.Text;

import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Stores the Atlantis levels in {@code levels.json}, by their full level id.
 */
@FileBackedObject(mod = Atlantis.ID, path = AtlantisLevelStorage.FILE_NAME)
public final class AtlantisLevelStorage implements Configuration {

    static final String FILE_NAME = "levels.json";
    private static final Text.Immutable WARNING_MESSAGE = Text.Immutable.of(Tags.DARK_RED + "Please restart the server to enable your new Atlantis level!");

    private Map<String, AtlantisLevel> levels = new HashMap<>();

    /**
     * Creates an empty storage.
     */
    public AtlantisLevelStorage() {
        // noop
    }

    /**
     * Writes {@code levels.json} with the superflat level {@code atlantis:example} if the settings turn it on and the file is
     * missing or holds no level. A file with a level, or one that cannot be read, stays as it is. It runs before any config
     * registers, because a registration starts reads that nobody waits for: the settings then give their defaults for a
     * moment, and an old read can replace new levels.
     */
    private static void writeDefaults() {
        var settings = AtlantisConfigFinder.readAlone(Settings.class);
        if (settings == null || !settings.isCreateDefaultAtlantisLevel()) {
            return;
        }

        var storage = AtlantisConfigFinder.readAlone(AtlantisLevelStorage.class);
        if (storage == null || !storage.levels.isEmpty()) {
            return;
        }

        var example = AtlantisLevel.builder("atlantis", "example")
                .chunkGenerator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR)
                .dimensionType(AtlantisLevelRegistry.UNIQUE_OVERWORLD_DIMENSION_TYPE)
                .build(false);
        storage.levels.put(example.id(), example);
        AtlantisConfigFinder.writeAlone(storage);
    }

    /**
     * Saves the level and tells operators to restart the server. The level exists only after the restart.
     */
    public void addLevel(AtlantisLevel level) {
        this.levels.put(level.id(), level);
        this.save();
        MessageUtils.sendToMatching(WARNING_MESSAGE, Permissions::isOperator);
    }

    /**
     * @param id the full level id, with its namespace
     */
    public @Nullable AtlantisLevel level(String id) {
        return this.levels.get(id);
    }

    /**
     * @return the levels, by their full level id
     */
    public Map<String, AtlantisLevel> levels() {
        return this.levels;
    }

    /**
     * Sets the levels. This does not save the file.
     *
     * @param worlds the new levels, by their full level id
     */
    public void setLevels(Map<String, AtlantisLevel> worlds) {
        this.levels = worlds;
    }

    /**
     * Before the configs are ready, this makes the file with the example level if the settings ask for it, and loads the file
     * immediately.
     */
    public static AtlantisLevelStorage instance() {
        if (!Atlantis.CONFIG.internal().ready()) {
            AtlantisLevelStorage.writeDefaults();
            return Atlantis.CONFIG.forcedImmediate(AtlantisLevelStorage.class, FileBackedObject.class, ___ -> {});
        }
        return Atlantis.CONFIG.get(AtlantisLevelStorage.class);
    }
}
