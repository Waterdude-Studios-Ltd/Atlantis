package de.waterdu.atlantis.addon.gradle

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.DataInputStream
import java.io.IOException
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Tests [RconClient] against a fake RCON server.
 */
class RconClientTest {

    /**
     * Checks the byte layout of an encoded packet.
     */
    @Test
    fun encodesPacket() {
        val expected = byteArrayOf(11, 0, 0, 0, 7, 0, 0, 0, 2, 0, 0, 0, 'l'.code.toByte(), 0, 0)
        assertArrayEquals(expected, RconClient.encode(7, RconClient.TYPE_COMMAND, "l"))
    }

    /**
     * Checks that a decoded packet matches the encoded one.
     */
    @Test
    fun decodesPacket() {
        val encoded = RconClient.encode(3, RconClient.TYPE_RESPONSE, "Reloaded §aexample")
        val packet = RconClient.decode(encoded.copyOfRange(Int.SIZE_BYTES, encoded.size))
        assertEquals(RconClient.Packet(3, RconClient.TYPE_RESPONSE, "Reloaded §aexample"), packet)
    }

    /**
     * Checks a login and a command against a server that accepts the password.
     */
    @Test
    fun runsCommand() {
        ServerSocket(0).use { server ->
            val received = mutableListOf<RconClient.Packet>()
            val serverThread = thread {
                server.accept().use { socket ->
                    val input = DataInputStream(socket.getInputStream())
                    val output = socket.getOutputStream()
                    val login = readPacket(input).also(received::add)
                    output.write(RconClient.encode(login.id, RconClient.TYPE_COMMAND, ""))
                    val command = readPacket(input).also(received::add)
                    output.write(RconClient.encode(command.id, RconClient.TYPE_RESPONSE, "Reloaded ${command.payload.substringAfterLast(' ')}"))
                }
            }

            val response = RconClient("localhost", server.localPort).use { client ->
                client.login("secret")
                client.command("atlantis trident reload example")
            }
            serverThread.join()

            assertEquals("Reloaded example", response)
            assertEquals(RconClient.TYPE_LOGIN, received[0].type)
            assertEquals("secret", received[0].payload)
            assertEquals(RconClient.TYPE_COMMAND, received[1].type)
        }
    }

    /**
     * Checks that a refused password fails the login.
     */
    @Test
    fun refusesWrongPassword() {
        ServerSocket(0).use { server ->
            val serverThread = thread {
                server.accept().use { socket ->
                    readPacket(DataInputStream(socket.getInputStream()))
                    socket.getOutputStream().write(RconClient.encode(-1, RconClient.TYPE_COMMAND, ""))
                }
            }

            RconClient("localhost", server.localPort).use { client ->
                assertThrows<IOException> { client.login("wrong") }
            }
            serverThread.join()
        }
    }

    /**
     * Reads one packet as the fake server.
     *
     * @param input the stream from the client
     * @return the packet
     */
    private fun readPacket(input: DataInputStream): RconClient.Packet {
        val header = ByteArray(Int.SIZE_BYTES)
        input.readFully(header)
        val body = ByteArray(ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).int)
        input.readFully(body)

        return RconClient.decode(body)
    }
}
