package de.waterdu.atlantis.addon.gradle.runs

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import java.io.File

/**
 * A minimal addon build in a folder of its own, which applies the plugins as an author does: the settings plugin with
 * its version from the repository that `functionalTest` publishes to, and the addon plugin without a version. All builds
 * share one TestKit folder, so that Gradle sets up Minecraft only once.
 *
 * @property name the name of the folder of the build
 */
class AddonBuild(private val name: String) {

    /**
     * The root folder of the build.
     */
    val dir: File = File(property("projects"), name)

    /**
     * The lines that go into `settings.gradle.kts` after the plugin request.
     */
    var settings: String = ""

    /**
     * The lines that go at the top of `settings.gradle.kts`, before `pluginManagement`.
     */
    var settingsImports: String = ""

    /**
     * The plugin request for the settings plugin in `settings.gradle.kts`, or an empty string for a build without it.
     */
    var settingsPluginRequest: String = "id(\"de.waterdu.atlantis.addon.settings\") version \"$VERSION\""

    /**
     * The plugin request for the addon plugin in `build.gradle.kts`.
     */
    var addonPluginRequest: String = "id(\"de.waterdu.atlantis.addon\")"

    /**
     * The lines that go into `build.gradle.kts` after the plugins block.
     */
    var build: String = ""

    /**
     * The extra lines of `gradle.properties`.
     */
    var properties: String = ""

    /**
     * More files of the build, by their path relative to the root folder. Each run writes them after it deletes the
     * files of the earlier run.
     */
    val files: MutableMap<String, String> = mutableMapOf()

    /**
     * Writes the build and runs it with the given arguments, and expects it to pass.
     *
     * @param arguments the arguments of the Gradle command line
     * @return the result of the build
     */
    fun run(vararg arguments: String): BuildResult = runner(arguments).build()

    /**
     * Writes the build and runs it with the given arguments, and expects it to fail.
     *
     * @param arguments the arguments of the Gradle command line
     * @return the result of the build
     */
    fun fail(vararg arguments: String): BuildResult = runner(arguments).buildAndFail()

    /**
     * Runs the build again with the given arguments, and expects it to pass. It keeps every file of the earlier run,
     * the configuration cache too, and writes nothing.
     *
     * @param arguments the arguments of the Gradle command line
     * @return the result of the build
     */
    fun runAgain(vararg arguments: String): BuildResult = gradle(arguments).build()

    /**
     * Writes the build files and makes a runner for them. It deletes every file of an earlier run first, except
     * Loom's cache, so that each run starts clean but does not remap the same mods again.
     *
     * @param arguments the arguments of the Gradle command line
     * @return the runner
     */
    private fun runner(arguments: Array<out String>): GradleRunner {
        clean()
        dir.mkdirs()
        dir.resolve("settings.gradle.kts").writeText(
            """
            |$settingsImports
            |pluginManagement {
            |    repositories {
            |        maven("${property("repository").replace("\\", "/")}")
            |        gradlePluginPortal()
            |        maven("https://maven.fabricmc.net/")
            |    }
            |}
            |
            |plugins {
            |    $settingsPluginRequest
            |}
            |
            |rootProject.name = "functional-addon"
            |$settings
            |""".trimMargin()
        )
        dir.resolve("build.gradle.kts").writeText(
            """
            |plugins {
            |    $addonPluginRequest
            |}
            |$build
            |""".trimMargin()
        )
        dir.resolve("gradle.properties").writeText("org.gradle.jvmargs=-Xmx3G\n$properties\n")
        files.forEach { (path, text) -> dir.resolve(path).apply { parentFile.mkdirs() }.writeText(text) }

        return gradle(arguments)
    }

    /**
     * Makes a runner for the build as it is on disk.
     *
     * @param arguments the arguments of the Gradle command line
     * @return the runner
     */
    private fun gradle(arguments: Array<out String>): GradleRunner = GradleRunner.create()
        .withProjectDir(dir)
        .withTestKitDir(File(property("testKit")))
        .withArguments(arguments.toList() + "--stacktrace")
        .forwardOutput()

    /**
     * Deletes the files of an earlier run, except Loom's cache in `.gradle/loom-cache`.
     */
    private fun clean() {
        dir.listFiles()?.filter { it.name != ".gradle" }?.forEach { it.deleteRecursively() }
        dir.resolve(".gradle").listFiles()?.filter { it.name != "loom-cache" }?.forEach { it.deleteRecursively() }
    }

    companion object {

        /**
         * The version of the plugins under test.
         */
        val VERSION: String = property("version")

        /**
         * The folder where the prepare tasks of all builds keep their downloads: the download cache of the plugin in the
         * Gradle home of TestKit.
         */
        val DOWNLOAD_CACHE: File = File(property("testKit"), "caches/atlantis/addon-runs")

        /**
         * Reads a setting that the `functionalTest` task passes to the tests.
         *
         * @param key the key of the setting, without the `addon.functional.` prefix
         * @return the value
         */
        private fun property(key: String): String =
            requireNotNull(System.getProperty("addon.functional.$key")) { "Run the tests with the functionalTest task, which sets addon.functional.$key." }
    }
}
