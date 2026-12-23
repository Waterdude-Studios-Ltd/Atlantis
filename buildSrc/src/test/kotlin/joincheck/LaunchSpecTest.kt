package joincheck

import org.gradle.api.GradleException
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.JavaExec
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Tests the changes to launch settings and the command line.
 */
class LaunchSpecTest {

    private val mdg = LaunchSpec(
        "/jdk/bin/java",
        "net.neoforged.devlaunch.Main",
        listOf(File("/a"), File("/b.jar")),
        listOf("-Dfile.encoding=UTF-8", "@/vm.txt"),
        listOf("--username", "Dev", "--gameDir", ".", "--quickPlayMultiplayer", "localhost:1"),
    )

    private val loom = LaunchSpec(
        "/jdk/bin/java",
        "net.fabricmc.devlaunchinjector.Main",
        emptyList(),
        listOf("@/argfile", "-Dfabric.dli.env=client"),
        listOf("nogui"),
    )

    /** Checks that the value after an existing game folder argument changes and nothing else does. */
    @Test
    fun forGameDirReplacesTheValueAfterGameDir() {
        val changed = mdg.forGameDir(File("/work/game"))
        assertEquals(listOf("--username", "Dev", "--gameDir", "/work/game", "--quickPlayMultiplayer", "localhost:1"), changed.args)
        assertEquals(mdg.copy(args = changed.args), changed)
    }

    /** Checks the form with an equals sign. */
    @Test
    fun forGameDirReplacesTheEqualsForm() {
        val changed = mdg.copy(args = listOf("--gameDir=.", "x")).forGameDir(File("/work/game"))
        assertEquals(listOf("--gameDir=/work/game", "x"), changed.args)
    }

    /** Checks that settings without a game folder argument stay as they are. */
    @Test
    fun forGameDirKeepsArgumentsWithoutGameDir() {
        assertEquals(loom, loom.forGameDir(File("/work/game")))
    }

    /** Checks that a game folder argument at the end, without a value, does not fail. */
    @Test
    fun forGameDirIgnoresGameDirWithoutValue() {
        val spec = mdg.copy(args = listOf("--gameDir"))
        assertEquals(spec, spec.forGameDir(File("/work/game")))
    }

    /** Checks that the player name replaces an existing one, and is added when there is none. */
    @Test
    fun withUsernameReplacesOrAdds() {
        assertEquals(listOf("--username", "Check", "--gameDir", ".", "--quickPlayMultiplayer", "localhost:1"), mdg.withUsername("Check").args)
        assertEquals(listOf("nogui", "--username", "Check"), loom.withUsername("Check").args)
    }

    /** Checks that arguments go after the existing ones. */
    @Test
    fun withArgsAppends() {
        assertEquals(listOf("nogui", "--a", "b"), loom.withArgs("--a", "b").args)
    }

    /** Checks that properties become JVM arguments in order, before the main class. */
    @Test
    fun withSystemPropertiesAddsDefinitions() {
        val changed = mdg.withSystemProperties(linkedMapOf("k" to "v", "x.y" to "1"))
        assertEquals(listOf("-Dfile.encoding=UTF-8", "@/vm.txt", "-Dk=v", "-Dx.y=1"), changed.jvmArgs)
        val command = changed.command()
        assertEquals(true, command.indexOf("-Dk=v") < command.indexOf("net.neoforged.devlaunch.Main"))
    }

    /** Checks the order of the command with a class path. */
    @Test
    fun commandHasJavaJvmArgumentsClasspathMainClassAndArguments() {
        assertEquals(
            listOf(
                "/jdk/bin/java", "-Dfile.encoding=UTF-8", "@/vm.txt", "-cp", "/a:/b.jar", "net.neoforged.devlaunch.Main",
                "--username", "Dev", "--gameDir", ".", "--quickPlayMultiplayer", "localhost:1",
            ),
            mdg.command(),
        )
    }

    /** Checks that an empty class path leaves out -cp. */
    @Test
    fun commandOmitsClasspathWhenEmpty() {
        assertEquals(
            listOf("/jdk/bin/java", "@/argfile", "-Dfabric.dli.env=client", "net.fabricmc.devlaunchinjector.Main", "nogui"),
            loom.command(),
        )
    }

    /** Checks that a run task whose class path provider is not a file collection fails with the name of the task. */
    @Test
    fun aClasspathProviderOfAnotherTypeFails() {
        val task = ProjectBuilder.builder().build().tasks.register("runWrong", WrongRun::class.java).get()

        val error = assertThrows(GradleException::class.java) { task.launchSpec() }

        assertEquals("classpathProvider of ':runWrong' is a java.lang.String, not a FileCollection", error.message)
    }

    /** A run task whose class path provider has a type that the join check cannot read. */
    abstract class WrongRun : JavaExec() {

        /** Gives a text in place of a file collection. */
        @Internal
        fun getClasspathProvider(): Any = "libraries"
    }
}
