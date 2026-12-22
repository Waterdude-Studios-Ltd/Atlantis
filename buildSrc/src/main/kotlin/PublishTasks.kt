import de.waterdu.atlantis.addon.gradle.remote.GenerateUpdateJson
import de.waterdu.atlantis.addon.gradle.remote.RestoreUpdateJson
import de.waterdu.atlantis.addon.gradle.remote.UploadUpdateJson
import org.gradle.api.Project
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.register

private const val GROUP = "publishing"
private const val FOR_REAL = "It uploads to the real server, unless -PdryRun is passed."

/**
 * Registers the tasks that publish Atlantis:
 * - `uploadMaven` and `uploadUpdateJson` each do one upload. If both are named, only their order is set.
 * - `publishToMavenRemote` does everything. Its steps `publishMaven` and `publishUpdateJson` depend on each other, so a
 *   step that fails stops the later ones, also with `--continue`: the update JSON never names a version that is not on
 *   the Maven.
 *
 * @param generate the task that generates the update JSON
 * @param restore the task that restores an update JSON whose upload was interrupted
 * @param uploadStaging sets up a task that uploads the staged artifacts
 * @param uploadUpdates sets up a task that uploads the update JSON
 */
fun Project.registerPublishTasks(
    generate: TaskProvider<GenerateUpdateJson>,
    restore: TaskProvider<RestoreUpdateJson>,
    uploadStaging: UploadMaven.() -> Unit,
    uploadUpdates: UploadUpdateJson.() -> Unit
) {
    generate.configure { mustRunAfter(restore) }

    val uploadMaven = tasks.register<UploadMaven>("uploadMaven") {
        group = GROUP
        description = "Uploads the staged Atlantis (universal jar), loader and addon Gradle plugin artifacts to the Waterdude maven over SFTP. $FOR_REAL"
        uploadStaging()
        mustRunAfter(generate)
    }

    tasks.register<UploadUpdateJson>("uploadUpdateJson") {
        group = GROUP
        description = "Uploads Atlantis' update JSON over SFTP. $FOR_REAL"
        uploadUpdates()
        dependsOn(restore)
        mustRunAfter(uploadMaven)
    }

    val publishMaven = tasks.register<UploadMaven>("publishMaven") {
        group = GROUP
        description = "The uploadMaven step of publishToMavenRemote, which needs the generated update JSON. $FOR_REAL"
        uploadStaging()
        dependsOn(restore, generate)
    }

    val publishUpdateJson = tasks.register<UploadUpdateJson>("publishUpdateJson") {
        group = GROUP
        description = "The last step of publishToMavenRemote: runs publishMaven, then uploads the update JSON. $FOR_REAL"
        uploadUpdates()
        dependsOn(restore, publishMaven)
    }

    tasks.register("publishToMavenRemote") {
        group = GROUP
        description = "Publishes Atlantis, its loader jars and the addon Gradle plugin to the Waterdude maven, and updates Atlantis' update JSON. $FOR_REAL"
        dependsOn(publishUpdateJson)
    }
}
