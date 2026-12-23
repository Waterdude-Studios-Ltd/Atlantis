package de.waterdu.atlantis.addon.gradle.lang

import de.waterdu.atlantis.addon.gradle.LangExtension
import de.waterdu.atlantis.addon.gradle.LangPlugin
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.named
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests the `generateLangClass` task that [LangPlugin] registers.
 */
class GenerateLangClassTest {

    @TempDir
    lateinit var directory: File

    /**
     * Checks that the task writes the class into the folder of its package, and that the output is a Java source
     * folder of the main source set.
     */
    @Test
    fun writesTheClassIntoThePackageFolder() {
        val project = project()
        langFile(project).apply {
            parentFile.mkdirs()
            writeText(LANG)
        }

        task(project).generate()

        val output = project.layout.buildDirectory.dir("generated/sources/atlantisLang/main/java").get().asFile
        val java = output.resolve("de/waterdu/example/Strings.java")
        assertTrue(java.isFile)
        assertTrue(java.readText().contains("public static final java.lang.String MOD = \"example\";"))
        assertTrue(output in project.extensions.getByType<SourceSetContainer>().getByName("main").java.srcDirs)
    }

    /**
     * Checks that a second plugin that registers the task fails with a message that names the two plugins.
     */
    @Test
    fun aSecondPluginIsRefused() {
        val project = project()
        val extension = project.extensions.getByType<LangExtension>()

        val message = assertThrows(GradleException::class.java) { project.registerLangClass(extension.modId, extension.packageName, extension.className) }.message.orEmpty()

        assertTrue("de.waterdu.atlantis.addon" in message && "de.waterdu.atlantis.lang" in message, message)
    }

    /**
     * Checks that the task empties its output folder and does not fail when the project has no lang file.
     */
    @Test
    fun withoutALangFileTheOutputIsEmpty() {
        val project = project()
        val stale = project.layout.buildDirectory.file("generated/sources/atlantisLang/main/java/de/waterdu/example/Strings.java").get().asFile
        stale.parentFile.mkdirs()
        stale.writeText("stale")

        task(project).generate()

        assertTrue(project.layout.buildDirectory.dir("generated/sources/atlantisLang/main/java").get().asFile.listFiles().isNullOrEmpty())
    }

    /**
     * Checks that every error of the lang file fails the task.
     */
    @Test
    fun errorsFailTheTask() {
        val project = project()
        langFile(project).apply {
            parentFile.mkdirs()
            writeText("Bad = \"x\"\nold = \"%1\"\n")
        }

        val message = assertThrows(GradleException::class.java) { task(project).generate() }.message.orEmpty()

        assertTrue(message.contains("META-INF/atlantis/lang.toml: Bad: "), message)
        assertTrue(message.contains("META-INF/atlantis/lang.toml: old: "), message)
        assertTrue(message.contains("META-INF/atlantis/lang.toml: prefixes: "), message)
    }

    /**
     * Checks that the package defaults to the group of the project, and that a blank package fails the task.
     */
    @Test
    fun blankPackageFails() {
        val project = project(group = "")
        langFile(project).apply {
            parentFile.mkdirs()
            writeText(LANG)
        }

        val message = assertThrows(GradleException::class.java) { task(project).generate() }.message

        assertEquals("Set the package of the lang class: atlantisLang { packageName = ... }", message)
        assertEquals("Strings", project.extensions.getByType<LangExtension>().className.get())
    }

    private fun project(group: String = "de.waterdu.example"): Project {
        val project = ProjectBuilder.builder().withProjectDir(directory).withName("example").build()
        project.group = group
        project.pluginManager.apply(LangPlugin::class.java)
        project.extensions.getByType<LangExtension>().modId.set("example")

        return project
    }

    private fun task(project: Project): GenerateLangClass = project.tasks.named<GenerateLangClass>("generateLangClass").get()

    private fun langFile(project: Project): File = project.file("src/main/resources/META-INF/atlantis/lang.toml")

    companion object {

        private val LANG = """
            text = "Text"

            [prefixes]
            prefix = "<gray>"
            success = "<green>"
            warning = "<red>"
        """.trimIndent()
    }
}
