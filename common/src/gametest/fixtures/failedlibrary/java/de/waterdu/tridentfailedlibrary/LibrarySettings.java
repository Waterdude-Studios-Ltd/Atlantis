package de.waterdu.tridentfailedlibrary;

import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.file.datatypes.Configuration;

/**
 * The config of the library fixture addon. The chunk generator of another addon reads it.
 */
@FileBackedObject(mod = FailedLibrary.ID, path = "settings")
public final class LibrarySettings implements Configuration {

    private int layers = 3;

    /**
     * @return the number of block layers of a generated level
     */
    public int layers() {
        return this.layers;
    }
}
