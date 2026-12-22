package de.waterdu.atlantis.addon.gradle.remote

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.Vector

/**
 * An SFTP channel that keeps its files in memory and can lose its connection at a given step. The tests of the
 * uploads use it, in `addon-gradle` and in Atlantis' `buildSrc`, so that they never need a server.
 *
 * @property posixRename whether the server announces `posix-rename@openssh.com`, so that a rename replaces its target
 * @property renameReplaces whether a rename replaces its target although the server does not announce it
 */
class FakeSftp(private val posixRename: Boolean = false, private val renameReplaces: Boolean = false) : ChannelSftp() {

    private val files = sortedMapOf<String, Content>()
    private val folders = sortedSetOf(".")
    private var clock = 1_700_000_000
    private var lossStep = -1
    private var lossAfterEffect = false
    private var lost = false

    /**
     * The operations since the last [connect], in order, such as `rename a b`.
     */
    val operations: MutableList<String> = mutableListOf()

    /**
     * The paths of all files after each operation that changes the server.
     */
    val states: MutableList<Set<String>> = mutableListOf()

    /**
     * Tells if a rename is refused, by its old and its new path, as for a folder without write access.
     */
    var refuseRename: (String, String) -> Boolean = { _, _ -> false }

    /**
     * Runs before each operation with its name, for example to change the server as another publisher does.
     */
    var beforeOperation: (String) -> Unit = {}

    /**
     * Tells if the deletion of a file is refused, by its path.
     */
    var refuseDeletion: (String) -> Boolean = { false }

    /**
     * Opens the connection again, and sets when it breaks next.
     *
     * @param lossStep the index of the operation at which the connection breaks, or `-1` to keep it
     * @param afterEffect whether the server still does that operation, so that only its answer is lost
     */
    fun connect(lossStep: Int, afterEffect: Boolean) {
        operations.clear()
        states.clear()
        lost = false
        this.lossStep = lossStep
        this.lossAfterEffect = afterEffect
    }

    /**
     * Writes a file and its folders without an operation, one second after the last one.
     *
     * @param path the path of the file
     * @param text the text of the file
     */
    fun write(path: String, text: String) {
        val key = key(path)
        generateSequence(key.substringBeforeLast('/', ".")) { if ('/' in it) it.substringBeforeLast('/') else null }.forEach(folders::add)
        files[key] = Content(text.toByteArray(), clock++)
    }

    /**
     * Deletes a file without an operation.
     *
     * @param path the path of the file
     */
    fun delete(path: String) {
        files.remove(key(path))
    }

    /**
     * Reads a file without an operation.
     *
     * @param path the path of the file
     * @return the text of the file, or `null` if it does not exist
     */
    fun text(path: String): String? = files[key(path)]?.bytes?.decodeToString()

    /**
     * Lists the paths of all files.
     *
     * @return the paths, sorted
     */
    fun paths(): List<String> = files.keys.toList()

    /**
     * Gives an extension that the server announces.
     *
     * @param key the name of the extension
     * @return `1` for `posix-rename@openssh.com` if the server has it, or `null`
     */
    override fun getExtension(key: String): String? = if (posixRename && key == "posix-rename@openssh.com") "1" else null

    /**
     * Uploads a file.
     *
     * @param src the local path
     * @param dst the remote path
     */
    override fun put(src: String, dst: String) = operation("put $dst") {
        val key = key(dst)
        if (key.substringBeforeLast('/', ".") !in folders) {
            throw missing(dst)
        }

        files[key] = Content(File(src).readBytes(), clock++)
        changed()
    }

    /**
     * Downloads a file.
     *
     * @param src the remote path
     * @return the content
     */
    override fun get(src: String): InputStream = operation("get $src") {
        ByteArrayInputStream(files[key(src)]?.bytes ?: throw missing(src))
    }

    /**
     * Renames a file. A target that exists is replaced only if the server supports it.
     *
     * @param oldpath the path of the file
     * @param newpath the new path
     */
    override fun rename(oldpath: String, newpath: String) = operation("rename $oldpath $newpath") {
        val content = files[key(oldpath)] ?: throw missing(oldpath)
        if (refuseRename(oldpath, newpath) || key(newpath) in files && !posixRename && !renameReplaces) {
            throw SftpException(SSH_FX_FAILURE, "Failure")
        }

        files.remove(key(oldpath))
        files[key(newpath)] = content
        changed()
    }

    /**
     * Deletes a file.
     *
     * @param path the path of the file
     */
    override fun rm(path: String) = operation("rm $path") {
        if (refuseDeletion(path)) {
            throw SftpException(SSH_FX_PERMISSION_DENIED, "Permission denied")
        }

        files.remove(key(path)) ?: throw missing(path)
        changed()
    }

    /**
     * Makes a folder.
     *
     * @param path the path of the folder
     */
    override fun mkdir(path: String) = operation("mkdir $path") {
        folders += key(path)
        changed()
    }

    /**
     * Reads the attributes of a file or a folder.
     *
     * @param path the path
     * @return the attributes
     */
    override fun stat(path: String): SftpATTRS = operation("stat $path") {
        val key = key(path)
        files[key]?.let { attributes(false, it.modified) } ?: if (key in folders) attributes(true, 0) else throw missing(path)
    }

    /**
     * Lists a folder.
     *
     * @param path the path of the folder
     * @return the entries, with `.` and `..`
     */
    override fun ls(path: String): Vector<LsEntry> = operation("ls $path") {
        val folder = key(path)
        if (folder !in folders) {
            throw missing(path)
        }

        val entries = Vector(listOf(entry(".", attributes(true, 0)), entry("..", attributes(true, 0))))
        folders.filter { it != "." && it.substringBeforeLast('/', ".") == folder }.forEach { entries += entry(it.substringAfterLast('/'), attributes(true, 0)) }
        files.filterKeys { it.substringBeforeLast('/', ".") == folder }.forEach { (key, content) -> entries += entry(key.substringAfterLast('/'), attributes(false, content.modified)) }
        entries
    }

    /**
     * Runs an operation, or breaks the connection at it.
     *
     * @param name the operation, for [operations]
     * @param action the effect of the operation
     * @return the result of the operation
     */
    private fun <T> operation(name: String, action: () -> T): T {
        if (lost) {
            throw SftpException(SSH_FX_FAILURE, "The connection is lost")
        }

        beforeOperation(name)
        val breaks = operations.size == lossStep
        operations += name
        if (!breaks) {
            return action()
        }

        lost = true
        if (lossAfterEffect) {
            action()
        }

        throw SftpException(SSH_FX_FAILURE, "The connection is lost")
    }

    /**
     * Records the paths after a change.
     */
    private fun changed() {
        states += files.keys.toSet()
    }

    /**
     * Gives the key of a path: without a leading `./` and a trailing `/`.
     *
     * @param path the path
     * @return the key
     */
    private fun key(path: String): String = path.removePrefix("./").trimEnd('/').ifEmpty { "." }

    /**
     * Gives the error of a path that does not exist.
     *
     * @param path the path
     * @return the error
     */
    private fun missing(path: String): SftpException = SftpException(SSH_FX_NO_SUCH_FILE, "No such file: $path")

    /**
     * Makes an entry of a listing. Its constructor is not public.
     *
     * @param name the name of the entry
     * @param attributes the attributes of the entry
     * @return the entry
     */
    private fun entry(name: String, attributes: SftpATTRS): LsEntry {
        val constructor = LsEntry::class.java.getDeclaredConstructor(String::class.java, String::class.java, SftpATTRS::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(name, name, attributes)
    }

    /**
     * Makes the attributes of an entry. Their constructor is not public, and their setter drops the type of the entry.
     *
     * @param folder whether the entry is a folder
     * @param modified the time of the last change, in seconds
     * @return the attributes
     */
    private fun attributes(folder: Boolean, modified: Int): SftpATTRS {
        val constructor = SftpATTRS::class.java.getDeclaredConstructor()
        constructor.isAccessible = true
        val permissions = SftpATTRS::class.java.getDeclaredField("permissions").apply { isAccessible = true }
        return constructor.newInstance().apply {
            setPERMISSIONS(0)
            permissions.setInt(this, if (folder) FOLDER else FILE)
            setACMODTIME(modified, modified)
        }
    }

    /**
     * The content of a file.
     *
     * @property bytes the bytes
     * @property modified the time of the last change, in seconds, which a rename keeps
     */
    private class Content(val bytes: ByteArray, val modified: Int)

    private companion object {
        const val FOLDER = 0x41ed
        const val FILE = 0x81a4
    }
}
