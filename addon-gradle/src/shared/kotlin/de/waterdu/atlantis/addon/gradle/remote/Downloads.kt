package de.waterdu.atlantis.addon.gradle.remote

import org.gradle.api.GradleException
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile

/**
 * Downloads files for builds and runs. A download is written to a part file of its own, `<name>.<random>.part`, and
 * moved into place with one atomic move only when it is complete and checked. So a download that fails or is cut
 * leaves no file that a later run could use, and two downloads of one file at once, in one process or in two, do not
 * touch each other's part file: the second move replaces the file with an equal complete one. The next run tries
 * again after a failure. The connection and each read time out.
 */
object Downloads {

    /**
     * The connect timeout, in milliseconds.
     */
    const val CONNECT_TIMEOUT = 20_000

    /**
     * The read timeout, in milliseconds.
     */
    const val READ_TIMEOUT = 60_000

    /**
     * Gives a file from the cache, and downloads it first if the cache does not have it, or if it has a file with
     * another SHA-1 than the expected one.
     *
     * @param url the URL of the file
     * @param target the file in the cache
     * @param sha1 the expected SHA-1 of the file, as hexadecimal digits, or `null` to not check it
     * @param overrideProperty the Gradle property that sets a local file in place of the download, for the error
     *     message, or `null` if there is none
     * @return [target]
     * @throws GradleException if the download fails
     */
    fun cached(url: String, target: File, sha1: String? = null, overrideProperty: String? = null): File {
        if (target.isFile && (sha1 == null || sha1(target).equals(sha1, ignoreCase = true))) {
            return target
        }

        fetch(url, target, sha1, overrideProperty)
        return target
    }

    /**
     * Downloads a file. It checks the length that the server announced, the SHA-1 if one is given, and that a `.jar`
     * file is a zip file. A failure deletes the part file of this download only.
     *
     * @param url the URL of the file
     * @param target the file to write
     * @param sha1 the expected SHA-1 of the file, as hexadecimal digits, or `null` to not check it
     * @param overrideProperty the Gradle property that sets a local file in place of the download, for the error
     *     message, or `null` if there is none
     * @throws GradleException if the download fails or the file is wrong
     */
    fun fetch(url: String, target: File, sha1: String? = null, overrideProperty: String? = null) {
        target.parentFile.mkdirs()
        val partial = Files.createTempFile(target.parentFile.toPath(), "${target.name}.", ".part").toFile()
        try {
            write(url, partial)
            check(partial, target.name, sha1)
            move(partial, target)
        } catch (e: IOException) {
            partial.delete()
            throw failure(url, e.message ?: e.javaClass.simpleName, overrideProperty, e)
        } catch (e: WrongFileException) {
            partial.delete()
            throw failure(url, e.message.orEmpty(), overrideProperty, e)
        }
    }

    /**
     * Gives the SHA-1 of a file.
     *
     * @param file the file
     * @return the SHA-1, as lowercase hexadecimal digits
     */
    fun sha1(file: File): String {
        val digest = MessageDigest.getInstance("SHA-1")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) {
                    break
                }

                digest.update(buffer, 0, read)
            }
        }

        return HexFormat.of().formatHex(digest.digest())
    }

    /**
     * Gives the SHA-1 of bytes.
     *
     * @param bytes the bytes
     * @return the SHA-1, as lowercase hexadecimal digits
     */
    fun sha1(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes))

    /**
     * Writes the body of a URL to a file.
     *
     * @param url the URL
     * @param file the file to write
     * @throws IOException if the connection fails, the server answers with an error, or the body is shorter than the
     *     server announced
     */
    private fun write(url: String, file: File) {
        val connection = URI(url).toURL().openConnection().apply {
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            setRequestProperty("User-Agent", USER_AGENT)
        }
        if (connection is HttpURLConnection && connection.responseCode !in HTTP_OK) {
            val status = connection.responseCode
            connection.disconnect()
            throw IOException("the server answered HTTP $status")
        }

        val expected = connection.contentLengthLong
        val written = connection.getInputStream().use { input -> Files.copy(input, file.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        if (expected >= 0 && written != expected) {
            throw IOException("the connection closed after $written of $expected bytes")
        }
    }

    /**
     * Checks a downloaded file.
     *
     * @param file the downloaded file
     * @param name the name of the file in its place
     * @param sha1 the expected SHA-1, or `null` to not check it
     * @throws WrongFileException if the SHA-1 is wrong, or a `.jar` file is not a zip file
     */
    private fun check(file: File, name: String, sha1: String?) {
        if (sha1 != null) {
            val actual = sha1(file)
            if (!actual.equals(sha1, ignoreCase = true)) {
                throw WrongFileException("the file has the SHA-1 $actual, not $sha1")
            }
        }

        if (name.endsWith(".jar") && runCatching { ZipFile(file).close() }.isFailure) {
            throw WrongFileException("the file is not a jar")
        }
    }

    /**
     * Moves a complete download into place.
     *
     * @param partial the complete download
     * @param target the file to replace
     */
    private fun move(partial: File, target: File) {
        try {
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /**
     * Makes the error of a failed download.
     *
     * @param url the URL
     * @param reason why the download failed
     * @param overrideProperty the Gradle property that sets a local file in place of the download, or `null`
     * @param cause the cause
     * @return the error
     */
    private fun failure(url: String, reason: String, overrideProperty: String?, cause: Exception): GradleException {
        val override = overrideProperty?.let { " To use a local file instead, set the Gradle property $it to its path." }.orEmpty()
        return GradleException("Could not download $url: $reason. The next run tries again.$override", cause)
    }

    /**
     * A downloaded file that is not the expected file.
     *
     * @param message why the file is wrong
     */
    private class WrongFileException(message: String) : Exception(message)

    private const val BUFFER_SIZE = 1 shl 16
    private const val USER_AGENT = "Atlantis-Gradle"
    private val HTTP_OK = 200..299
}
