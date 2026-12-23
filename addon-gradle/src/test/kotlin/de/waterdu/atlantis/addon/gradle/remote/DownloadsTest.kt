package de.waterdu.atlantis.addon.gradle.remote

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Tests [Downloads] against a local HTTP server.
 */
class DownloadsTest {

    @TempDir
    lateinit var dir: File

    /**
     * Checks that a download whose connection drops leaves no file, names the URL and the override property, and that
     * the next try downloads the whole file.
     */
    @Test
    fun aCutDownloadIsRetried() {
        val body = jarBytes()
        val target = dir.resolve("Pixelmon.jar")
        serve(listOf(Response(200, body, cutAfter = body.size / 2), Response(200, body))) { url ->
            val failure = assertThrows(GradleException::class.java) { Downloads.cached(url, target, overrideProperty = "addon.pixelmon.jar") }
            assertTrue(url in failure.message.orEmpty(), "the error names the URL: ${failure.message}")
            assertTrue("addon.pixelmon.jar" in failure.message.orEmpty(), "the error names the override: ${failure.message}")
            assertFalse(target.exists(), "no partial file is used")
            assertEquals(emptyList<String>(), dir.list()?.filter { it.endsWith(".part") }, "the partial file is deleted")

            assertEquals(target, Downloads.cached(url, target, overrideProperty = "addon.pixelmon.jar"))
            assertArrayEquals(body, target.readBytes())
        }
    }

    /**
     * Checks that two downloads of one file at once both pass and leave the complete file, because each one writes a
     * part file of its own.
     */
    @Test
    fun twoFetchesOfOneFileAtOnceBothSucceed() {
        val body = jarBytes()
        val target = dir.resolve("Pixelmon.jar")
        val started = CountDownLatch(2)
        serveSlowly(body, started) { url ->
            val failures = Collections.synchronizedList(mutableListOf<Throwable>())
            val fetches = (1..2).map {
                thread { runCatching { Downloads.fetch(url, target) }.onFailure(failures::add) }
            }
            fetches.forEach { it.join() }

            assertEquals(emptyList<Throwable>(), failures)
            assertArrayEquals(body, target.readBytes())
            assertEquals(emptyList<String>(), dir.list()?.filter { it.endsWith(".part") })
        }
    }

    /**
     * Checks that an HTTP error fails with the URL and the status, and leaves no file.
     */
    @Test
    fun anHttpErrorNamesTheUrl() {
        val target = dir.resolve("Vault.jar")
        serve(listOf(Response(404, "Not Found".toByteArray()))) { url ->
            val failure = assertThrows(GradleException::class.java) { Downloads.fetch(url, target) }
            assertEquals("Could not download $url: the server answered HTTP 404. The next run tries again.", failure.message)
            assertFalse(target.exists())
        }
    }

    /**
     * Checks that a file whose SHA-1 is not the expected one, and a jar that is not a zip file, are refused.
     */
    @Test
    fun aWrongFileIsRefused() {
        val body = jarBytes()
        serve(listOf(Response(200, body), Response(200, "<html>".toByteArray()))) { url ->
            val checked = dir.resolve("installer.jar")
            val wrongHash = assertThrows(GradleException::class.java) { Downloads.fetch(url, checked, sha1 = "0".repeat(40)) }
            assertTrue("SHA-1" in wrongHash.message.orEmpty(), wrongHash.message)
            assertFalse(checked.exists())

            val page = dir.resolve("page.jar")
            val notAJar = assertThrows(GradleException::class.java) { Downloads.fetch(url, page) }
            assertTrue("not a jar" in notAJar.message.orEmpty(), notAJar.message)
            assertFalse(page.exists())
        }
    }

    /**
     * Checks that a URL that is not valid, for example because of a space in a version, fails with the URL and the
     * override property, and leaves no part file.
     */
    @Test
    fun aUrlThatIsNotValidNamesTheProperty() {
        val target = dir.resolve("Vault.jar")
        listOf("https://example.com/1.7 .3/Vault.jar", "Vault.jar").forEach { url ->
            val failure = assertThrows(GradleException::class.java) { Downloads.fetch(url, target, overrideProperty = "addon.arclight.jar") }
            assertTrue(failure.message.orEmpty().startsWith("Could not download $url: the URL is not valid, "), failure.message)
            assertTrue("addon.arclight.jar" in failure.message.orEmpty(), failure.message)
            assertEquals(emptyList<String>(), dir.list()?.toList())
        }
    }

    /**
     * Checks that a cache folder that cannot be written fails with the URL of the download.
     */
    @Test
    fun aCacheThatCannotBeWrittenNamesTheUrl() {
        val cache = dir.resolve("cache").apply { mkdirs() }
        assumeTrue(cache.setWritable(false) && !cache.canWrite(), "the folder can be made read-only")
        try {
            val failure = assertThrows(GradleException::class.java) { Downloads.fetch("http://127.0.0.1:1/Vault.jar", cache.resolve("Vault.jar")) }
            assertTrue("Could not download http://127.0.0.1:1/Vault.jar" in failure.message.orEmpty(), failure.message)
        } finally {
            cache.setWritable(true)
        }
    }

    /**
     * Checks that a download deletes the part files of its own file that are older than a day, and no other file.
     */
    @Test
    fun oldPartFilesAreDeleted() {
        val old = dir.resolve("Pixelmon.jar.1.part").apply { writeText("old") }
        val recent = dir.resolve("Pixelmon.jar.2.part").apply { writeText("recent") }
        val other = dir.resolve("Vault.jar.3.part").apply { writeText("other") }
        listOf(old, other).forEach { it.setLastModified(System.currentTimeMillis() - 25 * 60 * 60 * 1_000L) }

        serve(listOf(Response(200, jarBytes()))) { url -> Downloads.fetch(url, dir.resolve("Pixelmon.jar")) }

        assertFalse(old.exists(), "the part file of a killed build is deleted")
        assertTrue(recent.isFile, "a download that can still run keeps its part file")
        assertTrue(other.isFile, "the part file of another download stays")
    }

    /**
     * Checks that a file in the cache is used without a connection, and that a cached file with a wrong SHA-1 is
     * downloaded again.
     */
    @Test
    fun aCachedFileIsUsed() {
        val target = dir.resolve("cached.jar")
        target.writeBytes(jarBytes("old.txt"))
        assertEquals(target, Downloads.cached("http://127.0.0.1:1/cached.jar", target))

        val body = jarBytes()
        serve(listOf(Response(200, body))) { url ->
            Downloads.cached(url, target, sha1 = Downloads.sha1(body))
            assertArrayEquals(body, target.readBytes())
        }
    }

    /**
     * Checks that a download with the wrong SHA-256 is tried once more, and that a second wrong file fails with both
     * hashes and the override property, and leaves no file.
     */
    @Test
    fun aWrongSha256IsDownloadedOnceMore() {
        val body = jarBytes()
        val wrong = jarBytes("wrong.txt")
        val expected = sha256(body)
        val target = dir.resolve("Pixelmon.jar")

        serve(listOf(Response(200, wrong), Response(200, body))) { url ->
            assertArrayEquals(body, Downloads.cached(url, target, sha256 = expected).readBytes())
        }

        target.delete()
        serve(listOf(Response(200, wrong), Response(200, wrong))) { url ->
            val failure = assertThrows(GradleException::class.java) { Downloads.cached(url, target, sha256 = expected, overrideProperty = "addon.pixelmon.jar") }
            listOf(url, "is not the expected one", expected, sha256(wrong), "updateRunChecksums", "addon.pixelmon.jar").forEach { assertTrue(it in failure.message.orEmpty(), failure.message) }
            assertFalse("tries again" in failure.message.orEmpty(), failure.message)
            assertFalse(target.exists())
        }
    }

    /**
     * Checks that a cached file with the wrong SHA-256 is deleted and downloaded once, that other files of the cache
     * stay, and that a failure of that one download leaves no file.
     */
    @Test
    fun aWrongCachedFileIsReplaced() {
        val body = jarBytes()
        val target = dir.resolve("Vault.jar").apply { writeBytes(jarBytes("wrong.txt")) }
        val other = dir.resolve("Pixelmon.jar").apply { writeText("other") }

        serve(listOf(Response(200, body))) { url -> Downloads.cached(url, target, sha256 = sha256(body)) }
        assertArrayEquals(body, target.readBytes())

        target.writeText("damaged")
        serve(listOf(Response(200, jarBytes("wrong.txt")), Response(200, body))) { url ->
            assertThrows(GradleException::class.java) { Downloads.cached(url, target, sha256 = sha256(body)) }
        }
        assertFalse(target.exists(), "the damaged file is deleted, and the wrong download is not used")
        assertTrue(other.isFile)
    }

    /**
     * Checks that a cached file is hashed again only if its size, its time stamp or the expected hash changed since the
     * last check.
     */
    @Test
    fun aCheckedFileIsNotHashedAgain() {
        val body = jarBytes()
        val target = dir.resolve("Pixelmon.jar").apply { writeBytes(body) }
        val noServer = "http://127.0.0.1:1/Pixelmon.jar"
        Downloads.cached(noServer, target, sha256 = sha256(body))
        val checked = target.lastModified()

        target.writeBytes(ByteArray(body.size))
        target.setLastModified(checked)
        assertEquals(target, Downloads.cached(noServer, target, sha256 = sha256(body)), "the size and the time stamp are those of the last check")

        val other = sha256(jarBytes("other.txt"))
        assertThrows(GradleException::class.java) { Downloads.cached(noServer, target, sha256 = other) }

        target.writeBytes(ByteArray(body.size))
        target.setLastModified(checked + 10_000)
        assertThrows(GradleException::class.java) { Downloads.cached(noServer, target, sha256 = sha256(body)) }
    }

    /**
     * Checks that a correct file in a cache that cannot be written is used, although its record cannot be written.
     */
    @Test
    fun aRecordThatCannotBeWrittenIsLeftOut() {
        val body = jarBytes()
        val expected = sha256(body)
        val cache = dir.resolve("cache").apply { mkdirs() }
        val target = cache.resolve("Vault.jar").apply { writeBytes(body) }
        assumeTrue(cache.setWritable(false) && !cache.canWrite(), "the folder can be made read-only")
        try {
            assertEquals(target, Downloads.cached("http://127.0.0.1:1/Vault.jar", target, sha256 = expected))
            assertEquals(listOf("Vault.jar"), cache.list()?.toList())
        } finally {
            cache.setWritable(true)
        }
    }

    /**
     * Gives the SHA-256 of bytes.
     *
     * @param bytes the bytes
     * @return the SHA-256
     */
    private fun sha256(bytes: ByteArray): String = Downloads.sha256(dir.resolve("hashed.bin").apply { writeBytes(bytes) })

    /**
     * Runs a test against a local HTTP server that sends the given responses, one for each connection.
     *
     * @param responses the responses, in order
     * @param test the test, which gets the URL of a file on the server
     */
    private fun serve(responses: List<Response>, test: (String) -> Unit) {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            val worker = thread {
                responses.forEach { response ->
                    runCatching { server.accept() }.getOrNull()?.use { socket -> answer(socket, response) }
                }
            }
            test("http://127.0.0.1:${server.localPort}/files/download.jar")
            server.close()
            worker.join()
        }
    }

    /**
     * Runs a test against a local HTTP server that answers each connection in a thread of its own, and sends the body
     * in small pieces only after every expected connection has started, so that the downloads overlap.
     *
     * @param body the body of every response
     * @param started counts down once for each connection
     * @param test the test, which gets the URL of a file on the server
     */
    private fun serveSlowly(body: ByteArray, started: CountDownLatch, test: (String) -> Unit) {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            val acceptor = thread {
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    thread {
                        socket.use {
                            val input = it.getInputStream().bufferedReader()
                            generateSequence { input.readLine() }.takeWhile { line -> line.isNotEmpty() }.count()
                            started.countDown()
                            started.await(10, TimeUnit.SECONDS)
                            val output = it.getOutputStream()
                            output.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            body.toList().chunked(SLOW_CHUNK).forEach { chunk ->
                                output.write(chunk.toByteArray())
                                output.flush()
                                Thread.sleep(1)
                            }
                        }
                    }
                }
            }
            test("http://127.0.0.1:${server.localPort}/files/download.jar")
            server.close()
            acceptor.join()
        }
    }

    /**
     * Reads a request and sends a response, or only the first part of its body.
     *
     * @param socket the connection
     * @param response the response
     */
    private fun answer(socket: Socket, response: Response) {
        val input = socket.getInputStream().bufferedReader()
        generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.count()

        val output = socket.getOutputStream()
        output.write("HTTP/1.1 ${response.status} Status\r\nContent-Length: ${response.body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        output.write(response.body, 0, response.cutAfter ?: response.body.size)
        output.flush()
    }

    /**
     * Gives the bytes of a small jar.
     *
     * @param entry the name of the one file in the jar
     * @return the bytes
     */
    private fun jarBytes(entry: String = "data.txt"): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry(entry))
            zip.write(Random(entry.hashCode()).nextBytes(256 * 1024))
            zip.closeEntry()
        }

        return bytes.toByteArray()
    }

    /**
     * A response of the local HTTP server.
     *
     * @property status the HTTP status
     * @property body the body, whose full length the response announces
     * @property cutAfter the number of bytes of the body to send before the connection closes, or `null` for all
     */
    private class Response(val status: Int, val body: ByteArray, val cutAfter: Int? = null)

    private companion object {
        const val SLOW_CHUNK = 4096
    }
}
