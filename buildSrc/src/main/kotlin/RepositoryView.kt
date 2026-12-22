import de.waterdu.atlantis.addon.gradle.remote.RemoteFiles
import java.io.File

interface RepositoryView {

    data class Entry(val name: String, val directory: Boolean, val modified: Long)

    fun list(path: String): List<Entry>

    fun read(path: String): String?

    /**
     * The repository on the server. [RemoteFiles] restores each file whose upload was interrupted before the view lists
     * or reads its folder.
     *
     * @param files the files of the server
     * @param root the remote path of the repository
     */
    class Sftp(private val files: RemoteFiles, root: String) : RepositoryView {
        private val root = root.trimEnd('/')

        /**
         * Lists a folder of the repository.
         *
         * @param path the path of the folder, relative to the repository
         * @return the entries, without the leftovers of interrupted uploads
         */
        override fun list(path: String) = files.list(resolve(path)).map { Entry(it.name, it.directory, it.modified) }

        /**
         * Reads a file of the repository.
         *
         * @param path the path of the file, relative to the repository
         * @return the content of the file, or `null` if it does not exist
         */
        override fun read(path: String) = files.read(resolve(path))

        private fun resolve(path: String) = if (path.isEmpty()) root else "$root/$path"
    }

    class Local(private val root: File) : RepositoryView {
        override fun list(path: String) = root.resolve(path).listFiles().orEmpty().map { Entry(it.name, it.isDirectory, it.lastModified() / 1000) }

        override fun read(path: String) = root.resolve(path).takeIf { it.isFile }?.readText()
    }

    class Overlay(private val top: RepositoryView, private val bottom: RepositoryView) : RepositoryView {
        override fun list(path: String): List<Entry> {
            val upper = top.list(path)
            val names = upper.map { it.name }.toSet()
            return upper + bottom.list(path).filterNot { it.name in names }
        }

        override fun read(path: String) = top.read(path) ?: bottom.read(path)
    }
}
