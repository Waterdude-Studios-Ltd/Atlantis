package de.waterdu.atlantis.addon.gradle.remote

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.SftpException
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.work.DisableCachingByDefault
import java.io.File
import java.util.UUID

/**
 * Base for tasks that work on a server over SFTP with password authentication. The server's host key must already be
 * in the global `known_hosts` file.
 *
 * Atlantis' build and the addon plugin share this class. Atlantis' `buildSrc` compiles it from the `addon-gradle`
 * sources.
 */
@DisableCachingByDefault(because = "Works on a remote server")
abstract class SftpTask : DefaultTask() {

    /**
     * The host name of the SFTP server.
     */
    @get:Input
    @get:Optional
    abstract val host: Property<String>

    /**
     * The port of the SFTP server.
     */
    @get:Input
    abstract val port: Property<Int>

    /**
     * The user name to log in with.
     */
    @get:Input
    @get:Optional
    abstract val user: Property<String>

    /**
     * The password to log in with. It is not an input, so it does not go into the task's fingerprint.
     */
    @get:Internal
    abstract val password: Property<String>

    /**
     * The start of the names of the Gradle properties that set [host], [user] and [password], for the error if one of
     * them is missing. Defaults to `waterdude.sftp`.
     */
    @get:Internal
    abstract val loginProperties: Property<String>

    /**
     * Whether the task only reads the server and writes nothing.
     */
    @get:Input
    abstract val dryRun: Property<Boolean>

    init {
        loginProperties.convention("waterdude.sftp")
    }

    /**
     * Opens an SFTP session, runs [action] with it and closes the session, also when the SFTP channel fails to open.
     *
     * @param action the action to run with the connected channel
     * @return the result of [action]
     * @throws GradleException if the host, the user or the password is not set
     */
    protected fun <T> withSftp(action: (ChannelSftp) -> T): T {
        requireLogin()
        val session = JSch().apply {
            setKnownHosts(File(System.getProperty("user.home"), ".ssh/known_hosts").path)
        }.getSession(user.get(), host.get(), port.get()).apply {
            setPassword(password.get())
            setConfig("StrictHostKeyChecking", "yes")
            setConfig("PreferredAuthentications", "password")
            connect(TIMEOUT)
        }
        var sftp: ChannelSftp? = null
        try {
            sftp = session.openChannel("sftp") as ChannelSftp
            sftp.connect(TIMEOUT)
            return action(sftp)
        } finally {
            sftp?.disconnect()
            session.disconnect()
        }
    }

    /**
     * Checks that the host, the user and the password are set.
     *
     * @throws GradleException if one of them is not set. The message names the Gradle properties to set.
     */
    private fun requireLogin() {
        val missing = listOf("host" to host, "user" to user, "password" to password).filterNot { (_, value) -> value.isPresent }
        if (missing.isEmpty()) {
            return
        }

        val names = missing.joinToString(" and ") { (key, _) -> "${loginProperties.get()}.$key" }
        throw GradleException("The SFTP login is not complete. Set $names, for example in ~/.gradle/gradle.properties. The user and the password must be those of the host.")
    }

    private companion object {
        const val TIMEOUT = 20_000
    }
}

/**
 * Reads a remote text file.
 *
 * @param path the remote path of the file
 * @return the content of the file, or `null` if it does not exist
 */
fun ChannelSftp.read(path: String): String? = try {
    get(path).use { it.readBytes().decodeToString() }
} catch (e: SftpException) {
    if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) null else throw e
}

/**
 * Makes a remote directory and each missing parent directory.
 *
 * @param path the remote path of the directory
 */
fun ChannelSftp.mkdirs(path: String) {
    var current = if (path.startsWith("/")) "" else "."
    for (part in path.split('/').filter { it.isNotEmpty() }) {
        current = "$current/$part"

        try {
            stat(current)
        } catch (e: SftpException) {
            if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw e

            mkdir(current)
        }
    }
}

/**
 * Lists a remote directory, without the `.` and `..` entries.
 *
 * @param path the remote path of the directory
 * @return the entries of the directory, or an empty list if it does not exist
 */
fun ChannelSftp.list(path: String): List<ChannelSftp.LsEntry> = try {
    ls(path).filterIsInstance<ChannelSftp.LsEntry>().filter { it.filename != "." && it.filename != ".." }
} catch (e: SftpException) {
    if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) emptyList() else throw e
}

/**
 * Uploads a file so that its URL never shows part of it: the file goes to a temporary name in the same directory,
 * then one rename replaces the target. A server that announces `posix-rename@openssh.com` replaces the target in one
 * step, and so do some servers that do not announce it.
 *
 * If the server refuses to replace a file, the old file first moves to `<name>.old-<id>`. If the connection breaks
 * between the two renames, only that old copy is left. [RemoteFiles] then restores it before it reads the folder, so read
 * a file that was uploaded with this function only with [RemoteFiles]. An old copy that the server does not delete after
 * the upload stays, and [RemoteFiles] deletes it later, because the new file is already live.
 *
 * @param local the local file
 * @param target the remote path of the file
 * @throws SftpException if the server refuses the upload. The target is then as before.
 * @throws GradleException if the target is left as its old copy, or if another upload changed it between the two renames
 */
fun ChannelSftp.putAtomic(local: String, target: String) {
    val suffix = UUID.randomUUID().toString().take(8)
    val temporary = "$target.part-$suffix"
    put(local, temporary)
    val refused = tryRename(temporary, target) ?: return

    if (getExtension(POSIX_RENAME) == "1") {
        throw discard(temporary, refused)
    }

    val old = "$target.old-$suffix"
    tryRename(target, old)?.let { error ->
        refused.addSuppressed(error)
        throw discard(temporary, refused)
    }
    tryRename(temporary, target)?.let { error ->
        tryRename(old, target)?.let { restore ->
            error.addSuppressed(restore)
            if (exists(target)) {
                throw GradleException("The upload of $target failed, because another upload changed it at the same time. Run the task again.", discard(temporary, error))
            }

            throw GradleException("The upload of $target was interrupted, and its old file is now $old. The next upload restores it.", error)
        }
        throw discard(temporary, error)
    }
    tryDelete(old)
}

/**
 * Tells if a remote file exists.
 *
 * @param path the path of the file
 * @return `true` if it exists, `false` if it does not or if the server does not answer
 */
private fun ChannelSftp.exists(path: String): Boolean = try {
    stat(path)
    true
} catch (e: SftpException) {
    false
}

/**
 * Deletes a remote file.
 *
 * @param path the path of the file
 * @return the error, or `null` if the file is deleted
 */
private fun ChannelSftp.tryDelete(path: String): SftpException? = try {
    rm(path)
    null
} catch (e: SftpException) {
    e
}

/**
 * Renames a remote file.
 *
 * @param from the path of the file
 * @param to the new path
 * @return the error, or `null` if the rename worked
 */
private fun ChannelSftp.tryRename(from: String, to: String): SftpException? = try {
    rename(from, to)
    null
} catch (e: SftpException) {
    e
}

/**
 * Deletes the temporary file of an upload that failed.
 *
 * @param temporary the path of the temporary file
 * @param error the error of the upload, which gets the error of the deletion as a suppressed one
 * @return [error]
 */
private fun ChannelSftp.discard(temporary: String, error: SftpException): SftpException {
    tryDelete(temporary)?.let(error::addSuppressed)
    return error
}

private const val POSIX_RENAME = "posix-rename@openssh.com"
