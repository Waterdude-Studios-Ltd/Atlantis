package games

import java.io.File

private const val USERNAME = "--username"

/**
 * The settings of one game process.
 *
 * @property java the path of the Java executable
 * @property mainClass the main class
 * @property classpath the class path for `-cp`; empty if the JVM arguments carry it, as Loom's argument file does
 * @property jvmArgs the JVM arguments, before the class path
 * @property args the program arguments, after the main class
 */
data class LaunchSpec(
    val java: String,
    val mainClass: String,
    val classpath: List<File>,
    val jvmArgs: List<String>,
    val args: List<String>,
)

/**
 * Points the game folder argument at a folder. The value after `--gameDir` (or after `--gameDir=`) becomes the absolute
 * path of [dir]; every other argument stays. Without such an argument, the working folder of the process is the game
 * folder.
 *
 * @param dir the game folder
 * @return the changed settings
 */
fun LaunchSpec.forGameDir(dir: File): LaunchSpec {
    val path = dir.absolutePath
    val changed = args.toMutableList()
    for (index in changed.indices) {
        if (changed[index] == "--gameDir" && index + 1 < changed.size) {
            changed[index + 1] = path
        } else if (changed[index].startsWith("--gameDir=")) {
            changed[index] = "--gameDir=$path"
        }
    }

    return copy(args = changed)
}

/**
 * Adds program arguments after the existing ones.
 *
 * @param extra the arguments
 * @return the changed settings
 */
fun LaunchSpec.withArgs(vararg extra: String): LaunchSpec = copy(args = args + extra)

/**
 * Sets the player name of a client: the value after `--username` changes, and without one the argument is
 * added.
 *
 * @param name the player name
 * @return the changed settings
 */
fun LaunchSpec.withUsername(name: String): LaunchSpec {
    val index = args.indexOf(USERNAME)
    if (index < 0) {
        return withArgs(USERNAME, name)
    }
    return copy(args = args.take(index + 1) + name + args.drop(index + 2))
}

/**
 * Adds system properties as `-Dkey=value` after the existing JVM arguments.
 *
 * @param props the properties
 * @return the changed settings
 */
fun LaunchSpec.withSystemProperties(props: Map<String, String>): LaunchSpec =
    copy(jvmArgs = jvmArgs + props.map { (key, value) -> "-D$key=$value" })

/**
 * Builds the command line: Java, JVM arguments, `-cp` and the class path (only if it is not empty), the main class and
 * the program arguments.
 *
 * @return the command, one entry per argument
 */
fun LaunchSpec.command(): List<String> {
    val command = mutableListOf(java)
    command += jvmArgs
    if (classpath.isNotEmpty()) {
        command += "-cp"
        command += classpath.joinToString(File.pathSeparator) { it.path }
    }
    command += mainClass
    command += args

    return command
}
