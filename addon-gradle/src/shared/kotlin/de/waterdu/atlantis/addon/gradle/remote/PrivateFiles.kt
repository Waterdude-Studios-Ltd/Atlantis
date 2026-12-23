package de.waterdu.atlantis.addon.gradle.remote

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/**
 * Limits files that hold a secret, such as an RCON password, to their owner.
 */
object PrivateFiles {

    private val OWNER_ONLY = PosixFilePermissions.fromString("rw-------")

    /**
     * Makes a file that only its owner can read and write, or limits an existing file to its owner. Call it before the
     * file gets its secret. It does nothing on a drive without POSIX permissions, such as one of Windows, or one with
     * FAT or exFAT on another system. If the permissions cannot be set, it only gives a warning, so that the caller can
     * still write the file.
     *
     * @param file the file, in a folder that exists
     * @param warn gets the text of the warning
     */
    fun ownerOnly(file: Path, warn: (String) -> Unit) {
        try {
            if (!Files.getFileStore(file.toAbsolutePath().parent).supportsFileAttributeView("posix")) {
                return
            }

            if (Files.exists(file)) {
                Files.setPosixFilePermissions(file, OWNER_ONLY)
            } else {
                Files.createFile(file, PosixFilePermissions.asFileAttribute(OWNER_ONLY))
            }
        } catch (e: IOException) {
            warn(warning(file, e))
        } catch (e: UnsupportedOperationException) {
            warn(warning(file, e))
        }
    }

    /**
     * Gives the text of the warning for a file whose permissions cannot be set.
     *
     * @param file the file
     * @param cause the cause
     * @return the text
     */
    private fun warning(file: Path, cause: Exception): String = "Other users of this computer can possibly read $file, which holds a password, because its permissions cannot be set: $cause."
}
