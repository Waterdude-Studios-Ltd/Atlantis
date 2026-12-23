package de.waterdu.atlantis.trident;

import org.jspecify.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Tells why an installed addon is off, or why a part of it is missing. {@link WorldGuard} collects these problems.
 *
 * @param name the ID of the addon, or its folder and file name if its ID is not known
 * @param id the ID of the addon, or {@code null} if it is not known
 * @param reason the reason, as a clause without an end mark, such as "it has no addon.json"
 * @param file the file or folder that Trident skipped, or {@code null} if the problem is not about one file
 */
public record AddonProblem(String name, @Nullable String id, TridentMessage reason, @Nullable Path file) {

    /**
     * Creates the problem of an addon whose ID is known.
     *
     * @param id the ID of the addon
     * @param reason the reason, as a clause without an end mark
     * @return the problem
     */
    public static AddonProblem of(String id, TridentMessage reason) {
        return new AddonProblem(id, id, reason, null);
    }

    /**
     * Creates the problem of a file whose addon ID is not known.
     *
     * @param file the file or folder that Trident skipped
     * @param reason the reason, as a clause without an end mark
     * @return the problem, with the folder and the name of the file as its name
     */
    public static AddonProblem ofFile(Path file, TridentMessage reason) {
        return new AddonProblem(Trident.describe(file), null, reason, file);
    }

    /**
     * Creates a problem that is about neither one addon nor one file.
     *
     * @param name what has the problem
     * @param reason the reason, as a clause without an end mark
     * @return the problem
     */
    public static AddonProblem ofName(String name, TridentMessage reason) {
        return new AddonProblem(name, null, reason, null);
    }

    /**
     * Names the file that Trident skipped, so that the problem ends when the owner deletes the file.
     *
     * @param skipped the file or folder
     * @return a copy of the problem with the file
     */
    public AddonProblem at(Path skipped) {
        return new AddonProblem(this.name, this.id, this.reason, skipped);
    }

    /**
     * Checks if the owner deleted the addon that has the problem: its file is gone, and no other file has its ID. One
     * or more other files with the ID keep the problem, because the start loaded none of them.
     *
     * @return {@code true} if nothing of the addon is installed now
     */
    boolean isGone() {
        if (this.file == null || Files.exists(this.file)) {
            return false;
        }
        return this.id == null || Trident.jars().stream().noneMatch(jar -> this.id.equals(Trident.idOfJar(jar)));
    }

    /**
     * @return the name and the reason in one line, without an end mark
     */
    public String describe() {
        return this.name + ": " + this.reason.plain();
    }
}
