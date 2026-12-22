package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.RconClient
import java.io.Closeable
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import kotlin.concurrent.thread

/**
 * A fake RCON server on the loopback address, which records the commands it gets. It accepts any password, unless
 * [refuseLogin] is set. After `stop`, it closes its port, as a server that stops does.
 *
 * @param refuseLogin whether the server refuses each password, as the server of another project does
 * @param answer gives the response to a command
 */
class FakeRcon(private val refuseLogin: Boolean = false, private val answer: (String) -> String = { "" }) : Closeable {

    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val worker = thread(isDaemon = true) { serve() }

    /**
     * The port of the server.
     */
    val port: Int = server.localPort

    /**
     * The commands that the server got, in order.
     */
    val commands: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /**
     * Gives the lines of a `server.properties` that point RCON at this server.
     *
     * @return the lines
     */
    fun serverProperties(): String = "enable-rcon=true\nrcon.port=$port\nrcon.password=functional\n"

    /**
     * Closes the port of the server.
     */
    override fun close() {
        server.close()
        worker.join(JOIN_MILLIS)
    }

    /**
     * Accepts connections until the port closes.
     */
    private fun serve() {
        while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: return
            socket.use { handle(it) }
        }
    }

    /**
     * Answers the packets of one connection.
     *
     * @param socket the connection
     */
    private fun handle(socket: Socket) {
        val input = DataInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        while (true) {
            val packet = runCatching { read(input) }.getOrNull() ?: return
            if (packet.type == RconClient.TYPE_LOGIN) {
                output.write(RconClient.encode(if (refuseLogin) -1 else packet.id, RconClient.TYPE_COMMAND, ""))
                continue
            }

            commands += packet.payload
            output.write(RconClient.encode(packet.id, RconClient.TYPE_RESPONSE, answer(packet.payload)))
            if (packet.payload == "stop") {
                server.close()
                return
            }
        }
    }

    /**
     * Reads one packet.
     *
     * @param input the stream from the client
     * @return the packet
     */
    private fun read(input: DataInputStream): RconClient.Packet {
        val header = ByteArray(Int.SIZE_BYTES)
        input.readFully(header)
        val body = ByteArray(ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).int)
        input.readFully(body)

        return RconClient.decode(body)
    }

    private companion object {
        const val JOIN_MILLIS = 5_000L
    }
}
