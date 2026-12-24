package robot

import games.LaunchSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files

/**
 * Tests the plan of a cell and the game folders that it gives.
 */
class GameFoldersTest {

    /** The temporary folder of a test. */
    @TempDir
    lateinit var root: File

    /** Checks that a plan that is written and read is the same plan. */
    @Test
    fun aPlanSurvivesItsFile() {
        val plan = robotPlan(root)
        val file = File(root, "plan.json")

        plan.write(file)

        assertEquals(plan, RunPlan.read(file))
    }

    /** Checks that both sides get the mod as a link and the addons as copies. */
    @Test
    fun bothSidesGetTheModsAndTheAddons() {
        val plan = robotPlan(root)

        prepareGameFolders(plan)

        for (side in listOf("server", "client")) {
            val mod = File(plan.folder, "$side/mods/mod.jar")
            assertTrue(Files.isSymbolicLink(mod.toPath()), "The $side has a copy of the mod")
            assertEquals("mod", mod.readText())
            assertEquals("addon", File(plan.folder, "$side/config/atlantis/trident/addon.jar").readText())
        }
    }

    /** Checks that the server has a quiet flat world and RCON, and that Pixelmon asks for no starter. */
    @Test
    fun theServerHasAQuietWorld() {
        val plan = robotPlan(root)

        prepareGameFolders(plan)

        val properties = File(plan.folder, "server/server.properties").readLines()
        assertTrue("level-type=minecraft\\:flat" in properties, properties.toString())
        assertTrue(properties.none { it.startsWith("spawn-animals") }, "The server would remove each Pokémon")
        assertTrue("enable-rcon=true" in properties, properties.toString())
        assertEquals("starter-on-join: false\n", File(plan.folder, "server/config/pixelmon/config.yml").readText())
    }

    /** Checks that no option of the client is there twice, because NeoForge does not start with such a file. */
    @Test
    fun noOptionIsThereTwice() {
        val plan = robotPlan(root)

        prepareGameFolders(plan)

        val keys = File(plan.folder, "client/options.txt").readLines().map { it.substringBefore(':') }
        assertEquals(keys.distinct(), keys)
        assertTrue("guiScale" in keys && "pauseOnLostFocus" in keys, keys.toString())
        assertFalse("" in keys, "An empty line")
    }
}

/**
 * Makes a plan with one mod and one addon.
 *
 * @param root the folder of the files
 * @return the plan
 */
internal fun robotPlan(root: File): RunPlan {
    val mod = File(root, "files/mod.jar").apply { parentFile.mkdirs() }.apply { writeText("mod") }
    val addon = File(root, "files/addon.jar").apply { writeText("addon") }
    val server = LaunchSpec("java", "Server", listOf(File("/a b/c.jar")), listOf("-Dx=\"1\""), listOf("nogui"))
    val client = LaunchSpec("java", "Client", emptyList(), emptyList(), emptyList())

    return RunPlan(RobotCell.ALL.first(), File(root, "cell"), server, client, listOf(mod), listOf(addon), File(root, "features"), "@a or @b", "It's \"one\"", 3)
}
