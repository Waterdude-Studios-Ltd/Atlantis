package robot

import games.GAME_OPTIONS
import games.writeServerFiles
import java.io.File
import java.nio.file.Files

/** The folder of the installed addons in a game folder. */
private const val ADDONS = "config/atlantis/trident"

/**
 * The settings of the server: a small flat world. Game rules keep it quiet, see [GameSession]. The setting `spawn-animals`
 * must stay on, because the server removes each animal without it, and a Pokémon is one.
 */
private val SERVER_SETTINGS = linkedMapOf(
    "level-type" to "minecraft\\:flat",
    "generate-structures" to "false",
    "spawn-protection" to "0",
    "view-distance" to "3",
    "simulation-distance" to "3",
    "max-tick-time" to "-1",
)

/** The options of the client that the robot needs besides [GAME_OPTIONS]. A fixed GUI scale gives the same picture each time. */
private const val ROBOT_OPTIONS = "guiScale:2\nlang:en_us\n"

/**
 * Makes the game folders of a cell, `server` and `client`, with the mods and the robot addons. A mod can be large, so the
 * folder gets a link to it and no copy.
 *
 * @param plan the plan of the cell
 */
fun prepareGameFolders(plan: RunPlan) {
    for (side in listOf("server", "client")) {
        val dir = File(plan.folder, side)
        val mods = File(dir, "mods").apply { mkdirs() }
        plan.mods.forEach { Files.createSymbolicLink(File(mods, it.name).toPath(), it.absoluteFile.toPath()) }
        plan.addons.forEach { it.copyTo(File(dir, "$ADDONS/${it.name}")) }
    }

    val server = File(plan.folder, "server")
    writeServerFiles(server, SERVER_SETTINGS)
    plan.cell.integration.prepareServer(server)
    File(plan.folder, "client/options.txt").writeText(GAME_OPTIONS + ROBOT_OPTIONS)
}
