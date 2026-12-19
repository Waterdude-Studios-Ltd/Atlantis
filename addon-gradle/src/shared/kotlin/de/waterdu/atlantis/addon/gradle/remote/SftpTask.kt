package de.waterdu.atlantis.addon.gradle.remote

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.SftpException
import org.gradle.api.DefaultTask
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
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
    abstract val user: Property<String>

    /**
     * The password to log in with. It is not an input, so it does not go into the task's fingerprint.
     */
    @get:Internal
    abstract val password: Property<String>

    /**
     * Whether the task only reads the server and writes nothing.
     */
    @get:Input
    abstract val dryRun: Property<Boolean>

    /**
     * Opens an SFTP session, runs [action] with it and closes the session, also when the SFTP channel fails to open.
     *
     * @param action the action to run with the connected channel
     * @return the result of [action]
     */
    protected fun <T> withSftp(action: (ChannelSftp) -> T): T {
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
 * then replaces the target. If the connection drops during the upload, only the temporary file is left.
 *
 * @param local the local file
 * @param target the remote path of the file
 */
fun ChannelSftp.putAtomic(local: String, target: String) {
    val suffix = UUID.randomUUID().toString().take(8)
    val temporary = "$target.part-$suffix"
    put(local, temporary)
    val old = "$target.old-$suffix"
    var moved = false
    try {
        rename(target, old)
        moved = true
    } catch (e: SftpException) {
        if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) {
            rm(temporary)
            throw e
        }
    }

    try {
        rename(temporary, target)
    } catch (e: SftpException) {
        if (moved) {
            rename(old, target)
        }

        rm(temporary)
        throw e
    }

    if (moved) {
        rm(old)
    }
}
