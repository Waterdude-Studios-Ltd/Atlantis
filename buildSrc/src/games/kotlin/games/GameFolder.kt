package games

import java.io.File
import java.security.SecureRandom

/** The port of the server of a check. */
const val SERVER_PORT = 25565

/** The RCON port of the server of a check. */
const val RCON_PORT = 25575

/** The file in each game folder that gets the output of the process. */
const val CONSOLE_LOG = "console.log"

/** The content of `options.txt` of a client game folder: it skips the first-run screens and lowers the load. */
val GAME_OPTIONS: String = """
    onboardAccessibility:false
    renderDistance:2
    simulationDistance:5
    maxFps:30
    graphicsMode:0
    menuBackgroundBlurriness:0
    narrator:0
    soundCategory_master:0.0
    pauseOnLostFocus:false
    tutorialStep:none
    skipMultiplayerWarning:true
    joinedFirstServer:true
""".trimIndent() + "\n"

private const val PASSWORD_BYTES = 16
private const val START_LINE = "Done ("
private val START_LOGS = listOf(CONSOLE_LOG, "logs/latest.log")

/**
 * Writes `server.properties` and `eula.txt` into the game folder of a server.
 *
 * @param dir the game folder
 * @param settings more lines for `server.properties`
 */
fun writeServerFiles(dir: File, settings: Map<String, String> = emptyMap()) {
    val password = ByteArray(PASSWORD_BYTES).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    val basic = linkedMapOf(
        "online-mode" to "false",
        "server-port" to SERVER_PORT.toString(),
        "enable-rcon" to "true",
        "rcon.port" to RCON_PORT.toString(),
        "rcon.password" to password,
    )
    File(dir, "server.properties").writeText((basic + settings).map { (key, value) -> "$key=$value\n" }.joinToString(""))
    File(dir, "eula.txt").writeText("eula=true\n")
}

/**
 * Checks if a server finished its start: the start line is in its console or in its log.
 *
 * @param dir the game folder
 * @return `true` if the server is ready for players
 */
fun isServerStarted(dir: File): Boolean = START_LOGS.any { File(dir, it).let { log -> log.isFile && START_LINE in log.readText() } }

/**
 * Finds the newest crash report of a game folder: a file in `crash-reports/` or a JVM `hs_err_pid*.log`.
 *
 * @param dir the game folder
 * @return the newest report, or `null` if there is none
 */
fun newestCrashReport(dir: File): File? {
    val reports = File(dir, "crash-reports").listFiles()?.filter { it.isFile }.orEmpty()
    val jvmReports = dir.listFiles { file -> file.name.startsWith("hs_err_pid") }?.toList().orEmpty()

    return (reports + jvmReports).maxByOrNull { it.lastModified() }
}
