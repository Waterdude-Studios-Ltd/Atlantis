package de.waterdu.atlantis.addon.gradle.remote

import org.gradle.api.tasks.JavaExec

/**
 * Starts an installed Arclight server. Arclight's launcher runs the server in the JVM that it starts in, so the JVM
 * arguments of the task, such as `-javaagent` and system properties, reach the game, and stopping that JVM stops the
 * server. Atlantis' own Arclight runs and the Arclight runs of addons use it.
 */
object ArclightLauncher {

    /**
     * The main class of the Arclight server jar.
     */
    const val MAIN_CLASS = "io.izzel.arclight.server.Launcher"

    /**
     * Sets up a task to start an Arclight server: the Arclight jar on the class path, its main class, `nogui`, the server
     * folder as the working folder, and the standard input of the build, so that console commands reach the server.
     *
     * @param task the task
     * @param arclightJar the Arclight server jar, as a notation of [org.gradle.api.Project.files]
     * @param runDir the server folder, as a notation of [org.gradle.api.Project.file]
     */
    fun configure(task: JavaExec, arclightJar: Any, runDir: Any) {
        task.classpath(arclightJar)
        task.mainClass.set(MAIN_CLASS)
        task.args(NOGUI)
        task.workingDir(runDir)
        task.standardInput = System.`in`
    }

    private const val NOGUI = "nogui"
}
