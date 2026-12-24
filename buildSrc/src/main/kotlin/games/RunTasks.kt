package games

import org.gradle.api.GradleException
import org.gradle.api.file.FileCollection
import org.gradle.api.logging.Logger
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.TaskProvider
import java.io.File

/** The environment variable that the entry point of the headless image sets to `1`. */
const val HEADLESS_VARIABLE = "ATLANTIS_HEADLESS"

/**
 * Refuses to start games outside the headless image, where a task would fill the Gradle home of the host with game files
 * and open windows on its desktop.
 *
 * @param task the name of the task
 * @param example the arguments of an example run
 * @param value the value of [HEADLESS_VARIABLE], or `null` if it is not set
 * @param note more text for the end of the message
 * @throws GradleException if the value is not `1`
 */
fun requireHeadless(task: String, example: String, value: String?, note: String = "") {
    if (value != "1") {
        throw GradleException(
            "$task runs only in the headless container. Run it with scripts/headless, for example " +
                "scripts/headless $task $example.$note",
        )
    }
}

/**
 * The run tasks of one loader.
 *
 * @property client the client run task
 * @property server the server run task
 */
data class LoaderRuns(val client: TaskProvider<JavaExec>, val server: TaskProvider<JavaExec>)

/**
 * Gives what a run task depends on, also through its input files, but not the run task itself.
 *
 * @return the dependencies
 */
fun TaskProvider<JavaExec>.runDependencies(): List<Any> = get().let { listOf(it.taskDependencies, it.inputs.files) }

/**
 * Writes the lines of the game processes to the log of a task.
 *
 * @property label the name of the check, which starts each line
 * @property logger the logger of the task
 */
class GradleGameLog(private val label: String, private val logger: Logger) : GameLog {

    /**
     * Logs what happened.
     *
     * @param text the text
     */
    override fun info(text: String) = logger.lifecycle("$label: $text")

    /**
     * Logs what went wrong.
     *
     * @param text the text
     */
    override fun warn(text: String) = logger.warn("$label: $text")
}

/**
 * Reads the launch settings of a run task the way its `exec` does. Call it after the dependencies of the task ran.
 * Loom's task keeps its class path in the argument file of its JVM arguments. ModDevGradle's task adds
 * `classpathProvider` as `-cp` at run time.
 *
 * @return the settings of the task
 */
fun JavaExec.launchSpec(): LaunchSpec {
    val java = javaLauncher.orNull?.executablePath?.asFile?.path
        ?: executable
        ?: File(System.getProperty("java.home"), "bin/java").path
    val provider = try {
        javaClass.getMethod("getClasspathProvider").invoke(this)
    } catch (_: NoSuchMethodException) {
        null
    }
    if (provider != null && provider !is FileCollection) {
        throw GradleException("classpathProvider of '$path' is a ${provider.javaClass.name}, not a FileCollection")
    }

    val providerClasspath = provider as FileCollection?
    val providerArgs = argumentProviders.flatMap { it.asArguments() }

    return LaunchSpec(
        java,
        mainClass.get(),
        providerClasspath?.files?.toList().orEmpty(),
        allJvmArgs,
        (args ?: emptyList()) + providerArgs,
    )
}
