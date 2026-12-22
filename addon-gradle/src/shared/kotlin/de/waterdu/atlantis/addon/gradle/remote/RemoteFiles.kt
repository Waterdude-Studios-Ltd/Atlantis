package de.waterdu.atlantis.addon.gradle.remote

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import java.io.File

/**
 * The files of a server, as the tasks that publish read and write them. It finishes what a broken [putAtomic] left:
 * before it reads, lists or writes in a folder for the first time, it looks for old copies there (`<name>.old-<id>`).
 * If `<name>` is missing, its newest old copy gets the name back. If `<name>` is there, its old copies are deleted. It
 * never lists the old copies and the temporary files of uploads.
 *
 * In a dry run, it changes nothing: it gives the content of the old copy under the name of the missing file.
 *
 * @param sftp the connected channel
 * @param dryRun whether to change nothing on the server
 * @param logger the logger for the restored files
 */
class RemoteFiles(private val sftp: ChannelSftp, private val dryRun: Boolean, private val logger: Logger) {

    private val oldCopies = mutableMapOf<String, Map<String, String>>()
    private val made = mutableSetOf<String>()

    /**
     * An entry of a remote folder.
     *
     * @property name the name of the entry
     * @property directory whether the entry is a folder
     * @property modified the time of the last change, in seconds
     */
    data class Entry(val name: String, val directory: Boolean, val modified: Long)

    /**
     * Lists a folder.
     *
     * @param folder the remote path of the folder
     * @return the entries of the folder, or an empty list if it does not exist
     * @throws GradleException if the server refuses to restore an old copy
     */
    fun list(folder: String): List<Entry> {
        val names = restore(folder).entries.associate { (name, copy) -> copy to name }
        return sftp.list(folder)
            .filter { it.filename in names || it.attrs.isDir || !TEMPORARY.containsMatchIn(it.filename) }
            .map { Entry(names[it.filename] ?: it.filename, it.attrs.isDir, it.attrs.mTime.toLong()) }
    }

    /**
     * Reads a text file.
     *
     * @param path the remote path of the file
     * @return the content of the file, or `null` if it does not exist
     * @throws GradleException if the server refuses to restore an old copy
     */
    fun read(path: String): String? {
        val folder = folderOf(path)
        val name = path.substringAfterLast('/')
        return sftp.read("$folder/${restore(folder)[name] ?: name}")
    }

    /**
     * Uploads a file with [putAtomic], and makes its folder if it is missing.
     *
     * @param local the local file
     * @param target the remote path of the file
     * @throws GradleException if the server refuses to restore an old copy, or the connection breaks while the file is
     *     replaced
     */
    fun put(local: File, target: String) {
        val folder = folderOf(target)
        if (made.add(folder)) {
            sftp.mkdirs(folder)
        }

        restore(folder)
        sftp.putAtomic(local.path, target)
    }

    /**
     * Restores the files of a folder whose replacement was interrupted, once for each folder.
     *
     * @param folder the remote path of the folder
     * @return the names of the old copies to read in a dry run, by the name of their missing file, or an empty map
     * @throws GradleException if the server refuses to restore an old copy
     */
    fun restore(folder: String): Map<String, String> = oldCopies.getOrPut(folder) {
        val files = sftp.list(folder).filterNot { it.attrs.isDir }
        val names = files.map { it.filename }.toSet()
        val missing = mutableMapOf<String, String>()
        files.filter { OLD_COPY.containsMatchIn(it.filename) }.groupBy { it.filename.replace(OLD_COPY, "") }.forEach { (name, copies) ->
            val newestFirst = copies.sortedByDescending { it.attrs.mTime }.map { it.filename }
            if (name in names) {
                delete(folder, newestFirst)
                return@forEach
            }

            if (dryRun) {
                missing[name] = newestFirst.first()
                logger.lifecycle("Would restore $folder/$name from ${newestFirst.first()}, which an interrupted upload left")
                return@forEach
            }

            restore(folder, name, newestFirst.first())
            delete(folder, newestFirst.drop(1))
        }
        missing
    }

    /**
     * Gives an old copy the name of its file back.
     *
     * @param folder the remote path of the folder
     * @param name the name of the missing file
     * @param copy the name of the old copy
     * @throws GradleException if the server refuses it
     */
    private fun restore(folder: String, name: String, copy: String) {
        try {
            sftp.rename("$folder/$copy", "$folder/$name")
        } catch (e: SftpException) {
            throw GradleException("An interrupted upload left $folder/$name only as $folder/$copy, and the server refused to restore it: ${e.message}. Rename it on the server, then run the task again.", e)
        }

        logger.lifecycle("Restored $folder/$name, whose upload was interrupted")
    }

    /**
     * Deletes old copies that are no longer needed. An old copy that the server does not delete does no harm, so it only
     * stays.
     *
     * @param folder the remote path of the folder
     * @param copies the names of the old copies
     */
    private fun delete(folder: String, copies: List<String>) {
        if (dryRun) {
            return
        }

        for (copy in copies) {
            try {
                sftp.rm("$folder/$copy")
            } catch (e: SftpException) {
                logger.info("Could not delete $folder/$copy: ${e.message}")
            }
        }
    }

    /**
     * Gives the folder of a remote file.
     *
     * @param path the remote path of the file
     * @return the remote path of the folder
     */
    private fun folderOf(path: String): String = path.substringBeforeLast('/', ".")

    private companion object {
        val OLD_COPY = Regex("\\.old-[0-9a-f]{8}$")
        val TEMPORARY = Regex("\\.(old|part)-[0-9a-f]{8}$")
    }
}
