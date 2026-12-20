package de.waterdu.atlantis.addon.gradle

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * A minimal client for the Source RCON protocol that Minecraft servers use. Each packet is a little-endian 32-bit
 * length, a request ID, a type, the UTF-8 payload and two NUL bytes.
 *
 * @param host the host of the server
 * @param port the RCON port of the server
 * @param timeoutMillis the connect and read timeout, in milliseconds
 */
class RconClient(host: String, port: Int, timeoutMillis: Int = DEFAULT_TIMEOUT) : Closeable {

    private val socket = Socket()
    private val input: DataInputStream
    private val output: OutputStream
    private var nextId = 1

    init {
        socket.connect(InetSocketAddress(host, port), timeoutMillis)
        socket.soTimeout = timeoutMillis
        input = DataInputStream(socket.getInputStream())
        output = socket.getOutputStream()
    }

    /**
     * Logs in with the RCON password.
     *
     * @param password the `rcon.password` of the server
     * @throws IOException if the server refuses the password or the connection fails
     */
    fun login(password: String) {
        val id = send(TYPE_LOGIN, password)
        val response = read()
        if (response.id == AUTH_FAILED || response.id != id) {
            throw IOException("The server refused the RCON password")
        }
    }

    /**
     * Runs a console command.
     *
     * @param command the command, without a leading slash
     * @return the output of the command
     * @throws IOException if the connection fails
     */
    fun command(command: String): String {
        val id = send(TYPE_COMMAND, command)
        val response = read()
        if (response.id != id) {
            throw IOException("Unexpected RCON response ID ${response.id}, expected $id")
        }
        return response.payload
    }

    /**
     * Waits until the server closes the connection, as it does when it stops. It reads and drops what the server
     * sends until then.
     *
     * @param timeoutMillis how long to wait, in milliseconds
     * @return `true` if the server closed the connection, `false` if it is still open after [timeoutMillis]
     */
    fun awaitClose(timeoutMillis: Long): Boolean {
        val deadline = System.nanoTime() + timeoutMillis * NANOS_PER_MILLI
        val buffer = ByteArray(BUFFER_SIZE)
        socket.soTimeout = POLL_MILLIS
        while (System.nanoTime() < deadline) {
            try {
                if (input.read(buffer) < 0) {
                    return true
                }
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: IOException) {
                return true
            }
        }

        return false
    }

    /**
     * Closes the connection.
     */
    override fun close() = socket.close()

    /**
     * Sends a packet.
     *
     * @param type the packet type
     * @param payload the payload
     * @return the request ID of the packet
     */
    private fun send(type: Int, payload: String): Int {
        val id = nextId++
        output.write(encode(id, type, payload))
        output.flush()

        return id
    }

    /**
     * Reads a packet.
     *
     * @return the packet
     */
    private fun read(): Packet {
        val header = ByteArray(Int.SIZE_BYTES)
        input.readFully(header)
        val length = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).int
        if (length < MIN_LENGTH || length > MAX_LENGTH) {
            throw IOException("Invalid RCON packet length $length")
        }

        val body = ByteArray(length)
        input.readFully(body)
        return decode(body)
    }

    /**
     * An RCON packet that the server sent.
     *
     * @param id the request ID
     * @param type the packet type
     * @param payload the payload
     */
    data class Packet(val id: Int, val type: Int, val payload: String)

    companion object {
        const val TYPE_RESPONSE = 0
        const val TYPE_COMMAND = 2
        const val TYPE_LOGIN = 3
        const val DEFAULT_TIMEOUT = 10_000
        private const val AUTH_FAILED = -1
        private const val MIN_LENGTH = 10
        private const val MAX_LENGTH = 1 shl 20
        private const val BUFFER_SIZE = 4096
        private const val POLL_MILLIS = 500
        private const val NANOS_PER_MILLI = 1_000_000L

        /**
         * Encodes a packet with its length prefix.
         *
         * @param id the request ID
         * @param type the packet type
         * @param payload the payload
         * @return the encoded packet
         */
        fun encode(id: Int, type: Int, payload: String): ByteArray {
            val bytes = payload.toByteArray(StandardCharsets.UTF_8)
            val length = 2 * Int.SIZE_BYTES + bytes.size + 2
            return ByteBuffer.allocate(Int.SIZE_BYTES + length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(length)
                .putInt(id)
                .putInt(type)
                .put(bytes)
                .put(0)
                .put(0)
                .array()
        }

        /**
         * Decodes a packet body, without its length prefix.
         *
         * @param body the packet body
         * @return the packet
         */
        fun decode(body: ByteArray): Packet {
            val buffer = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
            val id = buffer.int
            val type = buffer.int
            val payload = String(body, 2 * Int.SIZE_BYTES, body.size - 2 * Int.SIZE_BYTES - 2, StandardCharsets.UTF_8)
            return Packet(id, type, payload)
        }
    }
}
