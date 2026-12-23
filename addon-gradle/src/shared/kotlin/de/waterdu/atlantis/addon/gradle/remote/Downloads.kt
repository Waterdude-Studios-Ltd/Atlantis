package de.waterdu.atlantis.addon.gradle.remote

import org.gradle.api.GradleException
import org.gradle.api.logging.Logging
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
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
     * another hash than the expected one. It deletes a file with the wrong SHA-256, with a warning.
     *
     * A file with an expected SHA-256 is not hashed at each call: `<name>.sha256` next to it records the hash, the size and
     * the time stamp of the file at the last check, and the file is hashed again only if one of them changed.
     *
     * @param url the URL of the file
     * @param target the file in the cache
     * @param sha1 the expected SHA-1 of the file, as hexadecimal digits, or `null` to not check it
     * @param sha256 the expected SHA-256 of the file, as hexadecimal digits, or `null` to not check it
     * @param overrideProperty the Gradle property that sets a local file in place of the download, for the error
     *     message, or `null` if there is none
     * @return [target]
     * @throws GradleException if the download fails
     */
    fun cached(url: String, target: File, sha1: String? = null, sha256: String? = null, overrideProperty: String? = null): File {
        val hadFile = target.isFile
        if (hadFile && isExpected(target, sha1, sha256)) {
            return target
        }

        if (sha256 != null) {
            target.delete()
        }

        fetch(url, target, sha1, sha256, overrideProperty, retry = !hadFile)

        if (sha256 != null) {
            remember(target, record(target, sha256))
        }

        return target
    }

    /**
     * Downloads a file. It checks the length that the server announced, the hashes that are given, and that a `.jar`
     * file is a zip file. A file with the wrong SHA-256 is downloaded once more. A failure deletes the part file of this
     * download only. Before the download, it deletes the part files of the same file that are older than a day, which a
     * killed build left.
     *
     * @param url the URL of the file
     * @param target the file to write
     * @param sha1 the expected SHA-1 of the file, as hexadecimal digits, or `null` to not check it
     * @param sha256 the expected SHA-256 of the file, as hexadecimal digits, or `null` to not check it
     * @param overrideProperty the Gradle property that sets a local file in place of the download, for the error
     *     message, or `null` if there is none
     * @param retry whether to download a file with the wrong SHA-256 once more
     * @throws GradleException if the download fails or the file is wrong
     */
    fun fetch(url: String, target: File, sha1: String? = null, sha256: String? = null, overrideProperty: String? = null, retry: Boolean = true) {
        target.parentFile.mkdirs()
        deleteOldParts(target)
        try {
            try {
                download(url, target, sha1, sha256)
            } catch (e: WrongHashException) {
                if (!retry) {
                    throw e
                }

                download(url, target, sha1, sha256)
            }
        } catch (e: WrongHashException) {
            throw wrongHash(url, e, overrideProperty)
        } catch (e: IOException) {
            throw failure(url, e.message ?: e.javaClass.simpleName, overrideProperty, e)
        }
    }

    /**
     * Downloads a file to a part file, checks it and moves it into place. A failure deletes the part file.
     *
     * @param url the URL of the file
     * @param target the file to write
     * @param sha1 the expected SHA-1, or `null`
     * @param sha256 the expected SHA-256, or `null`
     * @throws IOException if the download fails or the file is wrong
     */
    private fun download(url: String, target: File, sha1: String?, sha256: String?) {
        val partial = Files.createTempFile(target.parentFile.toPath(), "${target.name}.", PART_SUFFIX).toFile()
        try {
            write(url, partial)
            check(partial, target.name, sha1, sha256)
            move(partial, target)
        } finally {
            partial.delete()
        }
    }

    /**
     * Whether a cached file has the expected hashes.
     *
     * @param file the file
     * @param sha1 the expected SHA-1, or `null`
     * @param sha256 the expected SHA-256, or `null`
     * @return `true` if each given hash is the hash of the file
     */
    private fun isExpected(file: File, sha1: String?, sha256: String?): Boolean {
        if (sha1 != null && !sha1(file).equals(sha1, ignoreCase = true)) {
            return false
        }

        if (sha256 == null) {
            return true
        }

        val recorded = recordOf(file)
        val expected = record(file, sha256)
        if (recorded.isFile && recorded.readText() == expected) {
            return true
        }

        val actual = sha256(file)
        if (!actual.equals(sha256, ignoreCase = true)) {
            logger.warn("$file has the SHA-256 $actual, not $sha256. It is deleted and downloaded again.")
            return false
        }

        remember(file, expected)
        return true
    }

    /**
     * Writes the record of a cached file. A record that cannot be written is left out, and the next call hashes the
     * file again.
     *
     * @param file the cached file
     * @param record the content of the record
     */
    private fun remember(file: File, record: String) {
        try {
            recordOf(file).writeText(record)
        } catch (e: IOException) {
            logger.info("Could not write the record of $file", e)
        }
    }

    /**
     * Gives the file that records the last check of a cached file.
     *
     * @param file the cached file
     * @return the record
     */
    private fun recordOf(file: File): File = File(file.path + ".sha256")

    /**
     * Gives the content of the record of a cached file that has a SHA-256.
     *
     * @param file the cached file
     * @param sha256 the SHA-256
     * @return the hash, the size and the time stamp of the file
     */
    private fun record(file: File, sha256: String): String = "${sha256.lowercase()} ${file.length()} ${file.lastModified()}\n"

    /**
     * Gives the SHA-1 of a file.
     *
     * @param file the file
     * @return the SHA-1, as lowercase hexadecimal digits
     */
    fun sha1(file: File): String = hash(file, "SHA-1")

    /**
     * Gives the SHA-256 of a file.
     *
     * @param file the file
     * @return the SHA-256, as lowercase hexadecimal digits
     */
    fun sha256(file: File): String = hash(file, "SHA-256")

    /**
     * Gives a hash of a file.
     *
     * @param file the file
     * @param algorithm the name of the algorithm
     * @return the hash, as lowercase hexadecimal digits
     */
    private fun hash(file: File, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm)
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
     * Deletes the part files of a download that are older than [PART_MAX_AGE_MILLIS]. No download that still runs has
     * such a file, because it writes to its part file all the time.
     *
     * @param target the file that the download writes
     */
    private fun deleteOldParts(target: File) {
        val limit = System.currentTimeMillis() - PART_MAX_AGE_MILLIS
        target.parentFile.listFiles { file -> file.name.startsWith("${target.name}.") && file.name.endsWith(PART_SUFFIX) && file.lastModified() < limit }?.forEach { it.delete() }
    }

    /**
     * Gives the URL of a text.
     *
     * @param url the text
     * @return the URL
     * @throws IOException if the text is not a valid URL, for example because of a space in a version
     */
    private fun parse(url: String): URL = try {
        URI(url).toURL()
    } catch (e: URISyntaxException) {
        throw IOException("the URL is not valid, ${e.reason}", e)
    } catch (e: IllegalArgumentException) {
        throw IOException("the URL is not valid, ${e.message}", e)
    }

    /**
     * Writes the body of a URL to a file.
     *
     * @param url the URL
     * @param file the file to write
     * @throws IOException if the URL is not valid, the connection fails, the server answers with an error, or the body
     *     is shorter than the server announced
     */
    private fun write(url: String, file: File) {
        val connection = parse(url).openConnection().apply {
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
     * @param sha256 the expected SHA-256, or `null` to not check it
     * @throws WrongHashException if the SHA-256 is wrong
     * @throws IOException if the SHA-1 is wrong, or a `.jar` file is not a zip file
     */
    private fun check(file: File, name: String, sha1: String?, sha256: String?) {
        if (sha256 != null) {
            val actual = sha256(file)
            if (!actual.equals(sha256, ignoreCase = true)) {
                throw WrongHashException("it has the SHA-256 $actual, not $sha256")
            }
        }

        if (sha1 != null) {
            val actual = sha1(file)
            if (!actual.equals(sha1, ignoreCase = true)) {
                throw IOException("the file has the SHA-1 $actual, not $sha1")
            }
        }

        if (name.endsWith(".jar") && runCatching { ZipFile(file).close() }.isFailure) {
            throw IOException("the file is not a jar")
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
    private fun failure(url: String, reason: String, overrideProperty: String?, cause: Exception): GradleException =
        GradleException("Could not download $url: $reason. The next run tries again.${localFile(overrideProperty)}", cause)

    /**
     * Makes the error of a downloaded file with the wrong SHA-256.
     *
     * @param url the URL
     * @param cause the cause, whose message has the two hashes
     * @param overrideProperty the Gradle property that sets a local file in place of the download, or `null`
     * @return the error
     */
    private fun wrongHash(url: String, cause: WrongHashException, overrideProperty: String?): GradleException =
        GradleException("The file from $url is not the expected one: ${cause.message}. If you changed its version in Atlantis' gradle.properties, run ./gradlew updateRunChecksums.${localFile(overrideProperty)}", cause)

    /**
     * Gives the sentence that names the property for a local file.
     *
     * @param overrideProperty the Gradle property, or `null` if there is none
     * @return the sentence with a space before it, or an empty text
     */
    private fun localFile(overrideProperty: String?): String =
        overrideProperty?.let { " To use a local file instead, set the Gradle property $it to its path." }.orEmpty()

    /**
     * A downloaded file that has another SHA-256 than the expected file.
     *
     * @param message the two hashes
     */
    private class WrongHashException(message: String) : IOException(message)

    private val logger = Logging.getLogger(Downloads::class.java)
    private const val BUFFER_SIZE = 1 shl 16
    private const val PART_SUFFIX = ".part"
    private const val PART_MAX_AGE_MILLIS = 24 * 60 * 60 * 1_000L
    private const val USER_AGENT = "Atlantis-Gradle"
    private val HTTP_OK = 200..299
}
