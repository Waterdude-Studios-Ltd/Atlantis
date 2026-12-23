package de.waterdu.atlantis.addon.gradle.remote

import org.gradle.api.GradleException
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap

/**
 * Installs files into the folders of a game folder, such as `mods` and `plugins`, and lists them in the manifest
 * `.atlantis-managed` of the game folder. The next install removes the files of the manifest that it does not place
 * again, so files that someone else put into the folders stay. Atlantis' own Arclight runs and the runs of addons use
 * it.
 *
 * An install holds the lock of the game folder ([withLock]), so two installs into one folder never run at once, in one
 * process or in two.
 */
object ManagedInstall {

    /**
     * The name of the manifest in the game folder. It lists each installed file by its path relative to the game
     * folder, one on each line.
     */
    const val MANIFEST = ".atlantis-managed"

    /**
     * The name of the lock file in the game folder.
     */
    const val LOCK = ".atlantis-managed.lock"

    /**
     * The monitor of each game folder, by its canonical path, for the installs of one process.
     */
    private val monitors = ConcurrentHashMap<String, Any>()

    /**
     * The canonical paths of the game folders whose lock the thread holds, so that an install in a [withLock] block does
     * not lock its folder again.
     */
    private val held = ThreadLocal.withInitial { mutableSetOf<String>() }

    /**
     * Installs files and writes the manifest.
     *
     * Files are copied, and the copy keeps the time stamp of its source. A copy whose size and time stamp are those of
     * its source stays. Only files in [linkFrom] are hard links, because a writer that changes a linked file in place
     * would change every game folder that links to it, and the files of Gradle's caches and of `~/.m2` are changed in
     * place. A link falls back to a copy where it is not possible, for example on another file system.
     *
     * Before it changes a file, the install lists the paths of the last install and of this one in the manifest. So
     * an install that fails midway still knows every file that it can have placed, and the next install removes them.
     *
     * A file that is already at its place in [root] stays as it is. It belongs to the author, so the manifest does not
     * list it, and no later install removes it.
     *
     * @param root the game folder
     * @param folders the files to install, by the folder relative to [root] that they go into. Each file keeps its name.
     * @param linkFrom the folder whose files become hard links, such as a download cache that only this code writes,
     *     or `null` to copy every file
     * @return the paths of the files, relative to [root]
     * @throws GradleException if a file does not exist, or two files would get the same path
     */
    fun install(root: File, folders: Map<String, Iterable<File>>, linkFrom: File? = null): List<String> {
        val placed = linkedMapOf<String, File>()
        for ((folder, files) in folders) {
            for (file in files) {
                val path = "$folder/${file.name}"
                if (!file.isFile) {
                    throw GradleException("${file.path} does not exist, so it cannot go to $path in ${root.path}.")
                }

                val other = placed.put(path, file)
                if (other != null && other != file) {
                    throw GradleException("Two files go to $path in ${root.path}: ${other.path} and ${file.path}. Give them different names.")
                }
            }
        }

        return withLock(root) {
            val manifest = root.resolve(MANIFEST)
            val previous = if (manifest.isFile) manifest.readLines().filter { it.isNotBlank() } else emptyList()
            val own = placed.filter { (path, file) -> isInPlace(file, root.resolve(path)) }.keys
            manifest.writeText((previous + placed.keys - own).distinct().joinToString("\n"))
            for (path in previous - placed.keys) {
                inside(root, path)?.delete()
            }

            val linkRoot = linkFrom?.toPath()?.toAbsolutePath()?.normalize()
            for ((path, file) in placed - own) {
                val link = linkRoot != null && file.toPath().toAbsolutePath().normalize().startsWith(linkRoot)
                place(file, root.resolve(path), link)
            }

            manifest.writeText((placed.keys - own).joinToString("\n"))
            placed.keys.toList()
        }
    }

    /**
     * Runs a block while it holds the lock of a game folder. The lock is a monitor in this process and a file lock on
     * `.atlantis-managed.lock` for other processes. A thread that already holds the lock can take it again.
     *
     * @param root the game folder, which is made if it does not exist
     * @param block the block
     * @return the result of the block
     */
    fun <T> withLock(root: File, block: () -> T): T {
        root.mkdirs()
        val key = root.canonicalPath
        if (key in held.get()) {
            return block()
        }

        return synchronized(monitors.computeIfAbsent(key) { Any() }) {
            FileChannel.open(root.resolve(LOCK).toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    held.get().add(key)
                    try {
                        block()
                    } finally {
                        held.get().remove(key)
                    }
                }
            }
        }
    }

    /**
     * Tells if a file is already at the path to install it at, also through a symbolic link to a folder. A hard link at
     * another path is not in place.
     *
     * @param source the file to install
     * @param target the path to install it at, with the name of [source]
     * @return `true` if both are the same path
     */
    private fun isInPlace(source: File, target: File): Boolean =
        target.exists() && source.absoluteFile.parentFile.canonicalFile == target.absoluteFile.parentFile.canonicalFile

    /**
     * Places one file.
     *
     * @param source the file to install
     * @param target the path to install it at
     * @param link whether to make a hard link
     */
    private fun place(source: File, target: File, link: Boolean) {
        target.parentFile.mkdirs()
        val same = target.exists() && runCatching { Files.isSameFile(source.toPath(), target.toPath()) }.getOrDefault(false)
        if (link && same) {
            return
        }

        if (!link && !same && target.isFile && target.length() == source.length() && target.lastModified() == source.lastModified()) {
            return
        }

        Files.deleteIfExists(target.toPath())
        if (!link) {
            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
            return
        }

        try {
            Files.createLink(target.toPath(), source.toPath())
        } catch (e: IOException) {
            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
        } catch (e: UnsupportedOperationException) {
            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
        }
    }

    /**
     * Resolves a path of the manifest, and refuses one that leaves the game folder.
     *
     * @param root the game folder
     * @param path the path, relative to [root]
     * @return the file, or `null` if the path leaves [root]
     */
    private fun inside(root: File, path: String): File? {
        val base = root.toPath().toAbsolutePath().normalize()
        val file = base.resolve(path).normalize()
        return if (file.startsWith(base) && file != base) file.toFile() else null
    }
}
