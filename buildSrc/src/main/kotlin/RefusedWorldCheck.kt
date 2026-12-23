import org.gradle.api.GradleException
import org.gradle.api.file.FileCollection
import org.gradle.api.tasks.JavaExec
import java.io.File
import java.time.Duration

/**
 * Makes a dev server run check that Atlantis refuses to open a world while installed addons are not complete. The run
 * starts with a world folder, the given addons, which all fail or are skipped, and the setting on in `atlantis.aon`.
 * The task fails unless the process ends with exit code 1, names each addon and the setting, makes no crash report and
 * leaves the world folder as it was.
 *
 * @param runDir the run folder of the server, which the task deletes first
 * @param addons the addon jars
 * @param addonIds the IDs that the error must name
 */
fun JavaExec.checkRefusedWorld(runDir: File, addons: FileCollection, addonIds: List<String>) {
    description = "Checks that a dedicated server refuses to open a world while an installed addon failed or was skipped."
    checkRefusal(runDir, addons, addonIds, RefusedWorld.SAVED_WORLD, emptySet())
}

/**
 * Makes a dev server run check that Atlantis refuses a world after its registries loaded, because a listener of an
 * addon threw in the load. The world is new, because the server must load its data packs. By then the game has made the
 * lock file of the world, but it must not have written `level.dat` or anything else.
 *
 * @param runDir the run folder of the server, which the task deletes first
 * @param addons the addon jars
 * @param addonIds the IDs that the error must name
 */
fun JavaExec.checkRefusedRegistry(runDir: File, addons: FileCollection, addonIds: List<String>) {
    description = "Checks that a dedicated server refuses a world while a registry listener of an addon fails."
    checkRefusal(runDir, addons, addonIds, emptyMap(), setOf(RefusedWorld.LOCK_FILE))
}

/**
 * Configures the run and the judgement of both checks.
 *
 * @param runDir the run folder of the server
 * @param addons the addon jars
 * @param addonIds the IDs that the error must name
 * @param world the files of the world and their content
 * @param allowed the files that the server can make in the world folder
 */
private fun JavaExec.checkRefusal(runDir: File, addons: FileCollection, addonIds: List<String>, world: Map<String, String>, allowed: Set<String>) {
    group = "verification"
    dependsOn(addons)
    args("nogui")
    isIgnoreExitValue = true
    timeout.set(Duration.ofMinutes(5))
    outputs.upToDateWhen { false }

    doFirst { RefusedWorld.prepare(runDir, addons.files, world) }
    doLast {
        val problems = RefusedWorld.problems(runDir, executionResult.get().exitValue, addonIds, world, allowed)
        if (problems.isNotEmpty()) {
            throw GradleException("The server did not refuse the world as it must:\n" + problems.joinToString("\n") { " - $it" } + "\nSee ${runDir.resolve("logs/latest.log")}")
        }
    }
}

/**
 * The IDs of the fixture addons that [checkRefusedWorld] installs: one that needs another version of Atlantis, one
 * whose setup throws, and a chain of three whose first addon fails.
 */
val REFUSED_ADDONS = listOf("trident_refused", "trident_failed", "trident_failed_library", "trident_failed_middle", "trident_failed_dependent")

/**
 * Makes the run folder of [checkRefusedWorld] and [checkRefusedRegistry], and judges the run, apart from Gradle, so
 * that tests can call it.
 */
object RefusedWorld {

    /** The key of the setting in `atlantis.aon`. */
    const val SETTING = "trident_require_all_addons"

    /** The start of the error that the server logs. */
    const val ERROR = "The server does not start, because these addons are not complete"

    /** The file that the game makes when it opens the folder of a world. */
    const val LOCK_FILE = "session.lock"

    private const val OLD_TIME = 1_000_000_000_000L

    /**
     * The files of a saved world and their content. They are no valid data, so a server that reads them logs an error.
     */
    val SAVED_WORLD = mapOf(
        "level.dat" to "level data",
        "region/r.0.0.mca" to "chunk data",
        "playerdata/00000000-0000-0000-0000-000000000000.dat" to "player data",
    )

    /**
     * Makes the run folder again, with a world, the addons and the setting.
     *
     * @param runDir the run folder
     * @param addons the addon jars
     * @param world the files of the world and their content, empty for a new world
     */
    fun prepare(runDir: File, addons: Collection<File>, world: Map<String, String>) {
        runDir.deleteRecursively()
        runDir.mkdirs()
        runDir.resolve("eula.txt").writeText("eula=true\n")
        runDir.resolve("server.properties").writeText("online-mode=false\nserver-ip=127.0.0.1\nlevel-name=world\n")
        runDir.resolve("config/atlantis").mkdirs()
        runDir.resolve("config/atlantis/atlantis.aon").writeText("{\n$SETTING: true\n}\n")
        addons.forEach { it.copyTo(runDir.resolve("config/atlantis/trident/${it.name}")) }

        for ((name, content) in world) {
            val file = runDir.resolve("world/$name")
            file.parentFile.mkdirs()
            file.writeText(content)
            file.setLastModified(OLD_TIME)
        }
    }

    /**
     * Judges a run.
     *
     * @param runDir the run folder
     * @param exitCode the exit code of the server
     * @param addonIds the IDs that the error must name
     * @param world the files of the world that [prepare] made
     * @param allowed the files that the server can make in the world folder
     * @return what is wrong, empty if the server refused the world as it must
     */
    fun problems(runDir: File, exitCode: Int, addonIds: List<String>, world: Map<String, String>, allowed: Set<String>): List<String> {
        val problems = mutableListOf<String>()
        if (exitCode != 1) {
            problems += "the exit code is $exitCode, not 1"
        }

        val log = runDir.resolve("logs/latest.log").takeIf { it.isFile }?.readText().orEmpty()
        val error = log.substringAfter(ERROR, "")
        if (error.isEmpty()) {
            problems += "the log has no error that starts with '$ERROR'"
        } else {
            addonIds.filter { "\n - $it: " !in error }.forEach { problems += "the error does not name the addon $it" }
            if ("'$SETTING'" !in error) {
                problems += "the error does not name the setting $SETTING"
            }
        }

        if (runDir.resolve("crash-reports").list().orEmpty().isNotEmpty()) {
            problems += "the server made a crash report"
        }

        val folder = runDir.resolve("world")
        val files = folder.walkTopDown().filter { it.isFile }.associateBy { it.relativeTo(folder).invariantSeparatorsPath }
        (files.keys - world.keys - allowed).forEach { problems += "the server made world/$it" }
        for ((name, content) in world) {
            val file = files[name]
            if (file == null || file.readText() != content || file.lastModified() != OLD_TIME) {
                problems += "the server changed world/$name"
            }
        }

        return problems
    }
}
