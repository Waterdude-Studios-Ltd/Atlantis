import de.waterdu.atlantis.addon.gradle.remote.GenerateUpdateJson
import de.waterdu.atlantis.addon.gradle.remote.RestoreUpdateJson
import org.gradle.api.Project
import org.gradle.kotlin.dsl.register
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the dependencies of the tasks that [registerPublishTasks] registers. No task runs.
 */
class PublishTasksTest {

    private val project = ProjectBuilder.builder().build().also {
        it.registerPublishTasks(it.tasks.register<GenerateUpdateJson>("generateUpdateJson"), it.tasks.register<RestoreUpdateJson>("restoreUpdateJson"), { }, { })
    }

    /**
     * Checks that each step of `publishToMavenRemote` depends on the step before it, so that a failed step stops the later
     * ones, also with `--continue`.
     */
    @Test
    fun eachPublishStepDependsOnTheOneBefore() {
        assertEquals(setOf("publishUpdateJson"), project.dependencies("publishToMavenRemote"))
        assertEquals(setOf("restoreUpdateJson", "publishMaven"), project.dependencies("publishUpdateJson"))
        assertEquals(setOf("restoreUpdateJson", "generateUpdateJson"), project.dependencies("publishMaven"))
        assertEquals(setOf("restoreUpdateJson"), project.order("generateUpdateJson"))
    }

    /**
     * Checks that the single uploads do not start each other, and that they keep their order if both are named.
     */
    @Test
    fun theSingleUploadsHaveOnlyAnOrder() {
        assertEquals(emptySet<String>(), project.dependencies("uploadMaven"))
        assertEquals(setOf("restoreUpdateJson"), project.dependencies("uploadUpdateJson"))
        assertEquals(setOf("generateUpdateJson"), project.order("uploadMaven"))
        assertEquals(setOf("uploadMaven"), project.order("uploadUpdateJson"))
    }

    /**
     * Checks that the description of each task that uploads says that it uses the real server.
     */
    @Test
    fun eachDescriptionNamesTheRealServer() {
        for (name in listOf("uploadMaven", "uploadUpdateJson", "publishMaven", "publishUpdateJson", "publishToMavenRemote")) {
            assertTrue("the real server" in project.tasks.getByName(name).description.orEmpty(), name)
        }
    }

    /**
     * Gives the tasks that a task depends on.
     *
     * @param name the name of the task
     * @return the names of the tasks
     */
    private fun Project.dependencies(name: String): Set<String> = tasks.getByName(name).let { it.taskDependencies.getDependencies(it) }.map { it.name }.toSet()

    /**
     * Gives the tasks that a task runs after, if they run.
     *
     * @param name the name of the task
     * @return the names of the tasks
     */
    private fun Project.order(name: String): Set<String> = tasks.getByName(name).let { it.mustRunAfter.getDependencies(it) }.map { it.name }.toSet()
}
