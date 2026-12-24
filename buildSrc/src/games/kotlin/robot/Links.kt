package robot

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import de.waterdu.atlantis.addon.gradle.RconClient
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.PrintWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Properties

/**
 * A step of a scenario did not find what it expects. The message is for the person who reads the report.
 */
class CheckFailure(message: String) : AssertionError(message)

/**
 * The connection to the robot in a client.
 */
fun interface RobotLink {

    /**
     * Lets the robot do something, and waits for the end.
     *
     * @param request the request
     * @return the answer
     * @throws CheckFailure if the robot cannot do it, or if the client is gone
     */
    fun ask(request: JsonObject): JsonObject
}

/**
 * The console of a server.
 */
fun interface ServerConsole {

    /**
     * Runs a command.
     *
     * @param command the command, without a slash
     * @return what the server answers
     * @throws CheckFailure if the server does not answer
     */
    fun run(command: String): String
}

/**
 * Connects the runner to the games.
 */
interface Connections {

    /**
     * Connects to the console of a server.
     *
     * @param dir the game folder of the server
     * @return the console
     * @throws IOException if the server does not listen
     */
    fun console(dir: File): ServerConsole

    /**
     * Connects to the robot in a client.
     *
     * @param port the port of the robot
     * @return the connection
     * @throws IOException if the robot does not listen yet
     */
    fun robot(port: Int): RobotLink
}

/**
 * Connects over the network of this computer: RCON for the console, and a socket for the robot.
 */
object LocalConnections : Connections {

    private const val LOCALHOST = "127.0.0.1"
    private const val CONNECT_MILLIS = 5_000
    private const val ANSWER_MILLIS = 90_000

    /**
     * Logs in to the console with the port and the password of `server.properties`.
     *
     * @param dir the game folder of the server
     * @return the console
     */
    override fun console(dir: File): ServerConsole {
        val properties = Properties().apply { File(dir, "server.properties").reader().use { load(it) } }
        val rcon = RconClient(LOCALHOST, properties.getProperty("rcon.port").toInt(), ANSWER_MILLIS)
        rcon.login(properties.getProperty("rcon.password"))

        return ServerConsole { command ->
            try {
                rcon.command(command)
            } catch (e: IOException) {
                throw CheckFailure("The server does not answer the command '$command' (${e.message}).")
            }
        }
    }

    /**
     * Opens the socket of the robot. Each request and each answer is one line. A request without an answer closes the socket,
     * because its late answer would count for the next request.
     *
     * @param port the port of the robot
     * @return the connection
     */
    override fun robot(port: Int): RobotLink {
        val socket = Socket()
        socket.connect(InetSocketAddress(InetAddress.getByName(LOCALHOST), port), CONNECT_MILLIS)
        socket.soTimeout = ANSWER_MILLIS
        val input = socket.getInputStream().bufferedReader()
        val output = PrintWriter(socket.getOutputStream().writer(), true)

        return RobotLink { request ->
            try {
                exchange(input, output, request)
            } catch (e: IOException) {
                socket.close()
                throw CheckFailure("The client does not answer the request $request (${e.message}).")
            }
        }
    }

    /**
     * Sends a request and reads the answer.
     *
     * @param input the answers of the robot
     * @param output the requests to the robot
     * @param request the request
     * @return the answer
     * @throws IOException if no answer comes in time
     */
    private fun exchange(input: BufferedReader, output: PrintWriter, request: JsonObject): JsonObject {
        output.println(request)
        val line = input.readLine() ?: throw CheckFailure("The client closed the connection at the request $request.")
        return readAnswer(line)
    }
}

/**
 * Reads the answer of a robot.
 *
 * @param text the answer: a JSON object, with `error` if the robot could not do it
 * @return the answer
 * @throws CheckFailure with the error, or if the text is no JSON object
 */
fun readAnswer(text: String): JsonObject {
    val answer = try {
        JsonParser.parseString(text) as? JsonObject
    } catch (_: JsonSyntaxException) {
        null
    } ?: throw CheckFailure("This is no answer of the robot: $text")

    answer["error"]?.let { throw CheckFailure(it.asString.trimEnd('.', '!') + ".") }
    return answer
}
