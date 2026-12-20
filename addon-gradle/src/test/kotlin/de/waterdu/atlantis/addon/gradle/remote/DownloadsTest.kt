package de.waterdu.atlantis.addon.gradle.remote

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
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
