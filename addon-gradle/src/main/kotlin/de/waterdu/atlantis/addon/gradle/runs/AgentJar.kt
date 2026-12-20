package de.waterdu.atlantis.addon.gradle.runs

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.work.DisableCachingByDefault
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.jar.Attributes
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry

/**
 * Extracts Atlantis' agent from the universal Atlantis jar into a jar of its own, for `-javaagent` of the ModDevGradle
 * server runs. The universal jar itself is not the agent, because it is also in the run's `mods` folder, and FML must
 * find Atlantis only once.
 *
 * The universal jar keeps the agent's classes under `META-INF/versions/<release>/de/waterdu/atlantis/agent/`, with the
 * release of the class files. The task takes them from the highest release that the game's Java runs, puts them at the
 * root of the agent jar, and copies the agent attributes of the universal jar's manifest.
 */
@DisableCachingByDefault(because = "it only copies a few classes")
abstract class AgentJar : DefaultTask() {

    /**
     * The universal Atlantis jar.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val universalJar: ConfigurableFileCollection

    /**
     * The Java release of the game.
     */
    @get:Input
    abstract val javaRelease: Property<Int>

    /**
     * The agent jar that the task writes.
     */
    @get:OutputFile
    abstract val agentJar: RegularFileProperty

    /**
     * Writes [agentJar].
     *
     * @throws GradleException if the universal jar has no agent for [javaRelease]
     */
    @TaskAction
    fun extract() {
        extract(universalJar.singleFile, agentJar.get().asFile, javaRelease.get())
    }

    companion object {

        /**
         * The name of the task in the hidden NeoForge run project.
         */
        const val TASK = "extractAtlantisAgent"

        /**
         * The name of the agent jar.
         */
        const val FILE_NAME = "atlantis-agent.jar"

        /**
         * Registers the task.
         *
         * @param project the hidden NeoForge run project
         * @param universalJar the configuration that resolves the universal Atlantis jar
         * @param javaRelease the Java release of the game
         * @param agentJar the agent jar to write
         * @return the task
         */
        fun register(project: Project, universalJar: Any, javaRelease: Int, agentJar: Provider<RegularFile>): TaskProvider<AgentJar> =
            project.tasks.register(TASK, AgentJar::class.java) {
                description = "Extracts Atlantis' agent from the universal Atlantis jar, for -javaagent of the NeoForge server runs."
                this.universalJar.from(universalJar)
                this.javaRelease.set(javaRelease)
                this.agentJar.set(agentJar)
            }

        /**
         * Writes the agent jar of a universal jar. It writes a part file first and moves it into place, so that a run
         * never sees half a jar.
         *
         * @param universal the universal Atlantis jar
         * @param target the agent jar
         * @param javaRelease the Java release of the game
         * @throws GradleException if the universal jar has no agent classes for a release up to [javaRelease], or no
         *     `Premain-Class` in its manifest
         */
        fun extract(universal: File, target: File, javaRelease: Int) {
            JarFile(universal).use { jar ->
                val entries = jar.entries().asSequence().mapNotNull { entry -> AGENT_ENTRY.matchEntire(entry.name)?.let { entry to it } }.toList()
                val release = entries.map { (_, match) -> match.groupValues[1].toInt() }.filter { it <= javaRelease }.maxOrNull()
                val premain = jar.manifest?.mainAttributes?.getValue(PREMAIN_CLASS)
                if (release == null || premain == null) {
                    throw GradleException("${universal.name} has no Atlantis agent for Java $javaRelease under META-INF/versions/<release>/$AGENT_PACKAGE. Use an Atlantis with the agent, or turn hotswap off with addon { hotswap { enabled = false } }.")
                }

                val manifest = Manifest()
                manifest.mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
                AGENT_ATTRIBUTES.forEach { key -> jar.manifest.mainAttributes.getValue(key)?.let { manifest.mainAttributes.putValue(key, it) } }

                target.parentFile.mkdirs()
                val part = File(target.parentFile, "${target.name}.part")
                JarOutputStream(part.outputStream(), manifest).use { out ->
                    entries.filter { (_, match) -> match.groupValues[1].toInt() == release }.forEach { (entry, match) ->
                        out.putNextEntry(ZipEntry(match.groupValues[2]))
                        jar.getInputStream(entry).use { it.copyTo(out) }
                        out.closeEntry()
                    }
                }
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }

        private const val PREMAIN_CLASS = "Premain-Class"
        private const val AGENT_PACKAGE = "de/waterdu/atlantis/agent/"
        private val AGENT_ENTRY = Regex("META-INF/versions/(\\d+)/($AGENT_PACKAGE.+\\.class)")
        private val AGENT_ATTRIBUTES = listOf(PREMAIN_CLASS, "Agent-Class", "Can-Redefine-Classes", "Can-Retransform-Classes")
    }
}
