package de.waterdu.atlantis.addon.gradle.runs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Tests the runs of the Fabric cells in real addon builds: the Loom dev runs of Fabric × None and the Loom production
 * runs of Fabric × Cobblemon, with their IntelliJ run configurations.
 */
class FabricRunsTest {

    /**
     * Checks that Fabric × None keeps the runs of the plugin before cells under the names of the cell: the dev addon from
     * the output folders, the agent and the hotswap properties on the server, `nogui` once, the client that joins the
     * cell's port, and the prepare task of the cell before both runs.
     */
    @Test
    fun fabricNoneKeepsTodaysRuns() {
        val build = AddonBuild("fabric-none-runs")

        val output = build.run("tasks", "--all", "-Didea.sync.active=true").output

        listOf(SERVER_TASK, CLIENT_TASK, "prepareAddonRunFabricNone", "addonReload", "addonStop").forEach { task ->
            assertTrue("\n$task - " in output, "the addon project has $task")
        }
        val configs = build.dir.resolve(RUN_CONFIGURATIONS)
        assertEquals(setOf(SERVER_XML, CLIENT_XML), configs.list()?.toSet(), "IntelliJ gets the two runs of the cell and no other")

        val server = configs.resolve(SERVER_XML).readText()
        val dir = build.dir.canonicalPath
        assertTrue("name=\"addon Server (Fabric, None)\"" in server, server)
        assertTrue("type=\"Application\"" in server, server)
        assertTrue(Regex("<module name=\"functional-addon.addonRun\"\\s*/>") in server, server)
        assertEquals("nogui", option(server, "PROGRAM_PARAMETERS"), "the server gets nogui once")
        assertEquals("\$PROJECT_DIR\$/run/fabric-none/server/", option(server, "WORKING_DIRECTORY"))
        val vmArgs = arguments(option(server, "VM_PARAMETERS"))
        assertTrue("-Datlantis.trident.dev=$dir/build/classes/java/main${File.pathSeparator}$dir/build/resources/main" in vmArgs, "the dev addon comes from the output folders: $vmArgs")
        assertTrue(vmArgs.any { it.startsWith("-javaagent:") && "atlantis-fabric" in it }, "the server loads Atlantis' agent: $vmArgs")
        assertTrue("-Datlantis.trident.hotswap.enabled=true" in vmArgs, "$vmArgs")
        assertTrue("-Datlantis.trident.watch=true" in vmArgs, "$vmArgs")

        val client = configs.resolve(CLIENT_XML).readText()
        assertTrue("name=\"addon Client (Fabric, None)\"" in client, client)
        assertEquals("--quickPlayMultiplayer 127.0.0.1:25610", option(client, "PROGRAM_PARAMETERS"), "the client joins the port of the cell")
        assertEquals("\$PROJECT_DIR\$/run/fabric-none/client/", option(client, "WORKING_DIRECTORY"))
        assertFalse("atlantis.trident.dev" in client, "the client does not load the addon")
        assertTrue(Regex("<option[^>]*name=\"Gradle.BeforeRunTask\"[^>]*>").find(server)?.value.orEmpty().contains("tasks=\":recordActiveRunFabricNone\""), "the IDE server run records its cell before launch: $server")
        assertFalse("Gradle.BeforeRunTask" in client, "the IDE client run records no cell: $client")

        val dryRun = build.runAgain(SERVER_TASK, CLIENT_TASK, "--dry-run").output
        assertTrue(":prepareAddonRunFabricNone SKIPPED" in dryRun, "the runs prepare the cell first: $dryRun")
        assertTrue(":recordActiveRunFabricNone SKIPPED" in dryRun, "the server run records its cell first: $dryRun")
        assertTrue(":$SERVER_TASK SKIPPED" in dryRun && ":$CLIENT_TASK SKIPPED" in dryRun, dryRun)
    }

    /**
     * Checks that Fabric × Cobblemon installs Cobblemon with the universal Atlantis jar and Fabric API into the `mods`
     * of its server and client, that its runs are Loom production runs that load the addon as its jar and add no mods
     * of their own, that the addon's own build gets neither Cobblemon nor the Kotlin plugin, and that IntelliJ gets
     * Gradle run configurations for the runs. Arclight Fabric × Cobblemon gets the same production client, which joins
     * the port of the Arclight cell.
     */
    @Test
    fun fabricCobblemonInstallsCobblemonInMods() {
        val build = AddonBuild("fabric-cobblemon-runs")
        build.settingsImports = IMPORTS
        build.settings = """
            |addonRuns {
            |    cell(Platform.FABRIC, Integration.COBBLEMON)
            |    cell(Platform.ARCLIGHT_FABRIC, Integration.COBBLEMON)
            |}
            """.trimMargin()
        build.build = FAKE_COBBLEMON + PRODUCTION_PROBE
        build.files.putAll(fakeCobblemon())

        build.run("help")
        val output = build.runAgain("prepareAddonRunFabricCobblemon", "-Didea.sync.active=true").output

        val modsOfCell = setOf("atlantis-10.0.0+1.21.1.jar", "fabric-api-0.116.17+1.21.1.jar", "fabric-1.8.3+1.21.1.jar")
        assertEquals(modsOfCell, build.dir.resolve("run/fabric-cobblemon/server/mods").list()?.toSet(), "the server gets Cobblemon in mods")
        assertEquals(modsOfCell, build.dir.resolve("run/fabric-cobblemon/client/mods").list()?.toSet(), "the client gets Cobblemon in mods")
        assertTrue("onboardAccessibility:false" in build.dir.resolve("run/fabric-cobblemon/client/options.txt").readLines())

        val dir = build.dir.canonicalPath
        val server = probe(output, SERVER_COBBLEMON)
        assertEquals("server", server["side"])
        assertEquals("0", server["mods"], "the server adds no mods of its own, because mods has them")
        assertEquals("run/fabric-cobblemon/server", server["dir"])
        assertEquals("nogui", server["program"], "the server gets nogui once")
        val jvmArgs = server.getValue("jvm").split('|')
        assertTrue("-Datlantis.trident.dev=$dir/build/libs/functional-addon.jar" in jvmArgs, "the server loads the addon as its jar: $jvmArgs")
        assertTrue("-javaagent:$dir/run/fabric-cobblemon/server/mods/atlantis-10.0.0+1.21.1.jar" in jvmArgs, "the agent is the universal jar: $jvmArgs")
        assertTrue("-Datlantis.trident.hotswap.enabled=true" in jvmArgs, "$jvmArgs")
        assertEquals("true", server["untracked"], "the server starts each time, never up to date")

        val client = probe(output, CLIENT_COBBLEMON)
        assertEquals("client", client["side"])
        assertEquals("0", client["mods"])
        assertEquals("run/fabric-cobblemon/client", client["dir"])
        assertEquals("--quickPlayMultiplayer|127.0.0.1:25614", client["program"], "the client joins the port of the cell")
        assertEquals("", client["jvm"], "the client does not load the addon")
        assertEquals("true", client["untracked"], "the client starts each time, never up to date")

        val arclight = probe(output, CLIENT_ARCLIGHT)
        assertEquals("client", arclight["side"])
        assertEquals("0", arclight["mods"])
        assertEquals("run/fabric-cobblemon/client", arclight["dir"], "the Arclight cell shares the client folder of Fabric × Cobblemon")
        assertEquals("--quickPlayMultiplayer|127.0.0.1:25634", arclight["program"], "the client joins the port of the Arclight cell")

        assertTrue("PROBE addon kotlin=false cobblemon=false" in output, "the addon's own build has no Kotlin plugin and no Cobblemon: $output")

        val configs = build.dir.resolve(RUN_CONFIGURATIONS)
        val serverConfig = configs.resolve("addon_Server__Fabric__Cobblemon_.xml").readText()
        assertTrue("name=\"addon Server (Fabric, Cobblemon)\" type=\"GradleRunConfiguration\"" in serverConfig, serverConfig)
        assertTrue("<option value=\":$SERVER_COBBLEMON\" />" in serverConfig, serverConfig)
        assertTrue("<option value=\":$CLIENT_COBBLEMON\" />" in configs.resolve("addon_Client__Fabric__Cobblemon_.xml").readText())
        assertTrue("<option value=\":$CLIENT_ARCLIGHT\" />" in configs.resolve("addon_Client__Arclight_Fabric__Cobblemon_.xml").readText())

        val dryRun = build.runAgain(SERVER_COBBLEMON, CLIENT_COBBLEMON, "--dry-run").output
        assertTrue(":prepareAddonRunFabricCobblemon SKIPPED" in dryRun, dryRun)
        assertTrue(":jar SKIPPED" in dryRun, "the server builds the addon's jar first: $dryRun")
        assertTrue(":recordActiveRunFabricCobblemon SKIPPED" in dryRun, "the server run records its cell first: $dryRun")
    }

    /**
     * Checks that Loom's default `runServer` and `runClient` fail and name the runs of the first selected cell, and that
     * Loom's default runs get no IntelliJ run configurations.
     */
    @Test
    fun loomsDefaultRunsNameTheRunsOfTheCells() {
        val fabric = AddonBuild("default-runs-fabric")
        fabric.files[ADDON_JSON] = ADDON_METADATA
        val server = fabric.fail("runServer").output
        assertTrue("The addon plugin turns runServer off. Run runAddonServerFabricNone, the run of the cell Fabric, None, or the run of another selected cell." in server, server)

        val cobblemon = AddonBuild("default-runs-cobblemon")
        cobblemon.files[ADDON_JSON] = ADDON_METADATA
        cobblemon.settingsImports = IMPORTS
        cobblemon.settings = """
            |addonRuns {
            |    cell(Platform.FABRIC, Integration.COBBLEMON)
            |}
            """.trimMargin()
        val client = cobblemon.fail("runClient").output
        assertTrue("Run runAddonClientFabricCobblemon, the run of the cell Fabric, Cobblemon" in client, client)

        cobblemon.runAgain("help", "-Didea.sync.active=true")
        assertEquals(setOf("addon_Server__Fabric__Cobblemon_.xml", "addon_Client__Fabric__Cobblemon_.xml"), cobblemon.dir.resolve(RUN_CONFIGURATIONS).list()?.toSet(), "Loom's default runs get no run configurations")
    }

    /**
     * Checks that the run configurations of the plugin before cells, with the names of the addon plugin and of the Tine
     * plugin before the rename, are deleted at the first IntelliJ sync, once, and that other run configurations stay.
     */
    @Test
    fun oldRunConfigurationsAreRemovedOnce() {
        val build = AddonBuild("old-run-configurations")
        OLD_CONFIGS.forEach { build.files["$RUN_CONFIGURATIONS/$it"] = "<component name=\"ProjectRunConfigurationManager\" />\n" }
        build.files["$RUN_CONFIGURATIONS/Mine.xml"] = "<component name=\"ProjectRunConfigurationManager\" />\n"

        build.run("help", "-Didea.sync.active=true")

        val configs = build.dir.resolve(RUN_CONFIGURATIONS)
        OLD_CONFIGS.forEach { assertFalse(configs.resolve(it).exists(), "the sync deletes $it") }
        assertTrue(configs.resolve("Mine.xml").isFile, "the sync keeps other run configurations")
        assertTrue(configs.resolve(SERVER_XML).isFile, "the sync writes the runs of the cell")

        configs.resolve(OLD_CONFIGS.first()).writeText("<component name=\"ProjectRunConfigurationManager\" />\n")
        build.runAgain("help", "-Didea.sync.active=true")

        assertTrue(configs.resolve(OLD_CONFIGS.first()).isFile, "a later sync keeps a run configuration with an old name")
    }

    /**
     * Checks that an addon that applies the Kotlin plugin with a version in its build script, as the style guide shows,
     * configures with the settings plugin, because the plugins bring no Kotlin Gradle plugin.
     */
    @Test
    fun aKotlinAddonConfigures() {
        val build = AddonBuild("kotlin-addon")
        build.addonPluginRequest = "kotlin(\"jvm\") version \"2.2.20\"\n    id(\"de.waterdu.atlantis.addon\")"

        val output = build.run("projects").output

        assertTrue("Root project 'functional-addon'" in output, output)
    }

    /**
     * Reads the value of an option of an IntelliJ run configuration.
     *
     * @param xml the run configuration
     * @param name the name of the option
     * @return the value, with `&quot;` turned back into quotes
     */
    private fun option(xml: String, name: String): String =
        Regex("<option name=\"$name\" value=\"([^\"]*)\"\\s*/>").find(xml)?.groupValues?.get(1)?.replace("&quot;", "\"")
            ?: throw AssertionError("The run configuration has no $name: $xml")

    /**
     * Splits the arguments of an IntelliJ run configuration, as Loom joins them: an argument with a space is in quotes.
     *
     * @param value the arguments
     * @return the arguments, without the quotes
     */
    private fun arguments(value: String): List<String> = Regex("\"[^\"]*\"|\\S+").findAll(value).map { it.value.removeSurrounding("\"") }.toList()

    /**
     * Reads the probe line of a production run task.
     *
     * @param output the output of the build
     * @param task the name of the task
     * @return the values of the line, by key
     */
    private fun probe(output: String, task: String): Map<String, String> {
        val line = output.lines().firstOrNull { it.startsWith("PROBE $task\t") } ?: throw AssertionError("No probe of $task: $output")
        return line.removePrefix("PROBE $task\t").split('\t').associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    /**
     * Gives the files of a Maven repository with a fake Cobblemon for Fabric, so that the tests do not download the
     * 151 MB jar.
     *
     * @return the files, by their path in the build
     */
    private fun fakeCobblemon(): Map<String, String> {
        val path = "fake-repo/com/cobblemon/fabric/1.8.3+1.21.1/fabric-1.8.3+1.21.1"
        return mapOf(
            "$path.jar" to "a fake Cobblemon",
            "$path.pom" to """
                |<project>
                |  <modelVersion>4.0.0</modelVersion>
                |  <groupId>com.cobblemon</groupId>
                |  <artifactId>fabric</artifactId>
                |  <version>1.8.3+1.21.1</version>
                |</project>
                |""".trimMargin()
        )
    }

    private companion object {
        const val RUN_CONFIGURATIONS = ".idea/runConfigurations"
        const val ADDON_JSON = "src/main/resources/addon.json"
        const val ADDON_METADATA = """{"id": "functional", "version": "1.0.0"}"""
        const val SERVER_TASK = "runAddonServerFabricNone"
        const val CLIENT_TASK = "runAddonClientFabricNone"
        const val SERVER_COBBLEMON = "runAddonServerFabricCobblemon"
        const val CLIENT_COBBLEMON = "runAddonClientFabricCobblemon"
        const val CLIENT_ARCLIGHT = "runAddonClientArclightFabricCobblemon"
        const val SERVER_XML = "addon_Server__Fabric__None_.xml"
        const val CLIENT_XML = "addon_Client__Fabric__None_.xml"
        val OLD_CONFIGS = listOf("Addon_Server.xml", "Addon_Client.xml", "Tine_Server.xml", "Tine_Client.xml")
        const val IMPORTS = """
            import de.waterdu.atlantis.addon.gradle.runs.Integration
            import de.waterdu.atlantis.addon.gradle.runs.Platform
        """

        val FAKE_COBBLEMON = """
            |repositories {
            |    exclusiveContent {
            |        forRepository { maven(uri("fake-repo")) { name = "FakeCobblemon" } }
            |        filter { includeGroup("com.cobblemon") }
            |    }
            |}
            |""".trimMargin()

        val PRODUCTION_PROBE = """
            |
            |gradle.projectsEvaluated {
            |    listOf("$SERVER_COBBLEMON", "$CLIENT_COBBLEMON", "$CLIENT_ARCLIGHT").forEach { name ->
            |        val task = tasks.getByName(name) as net.fabricmc.loom.task.prod.AbstractProductionRunTask
            |        val side = if (task is net.fabricmc.loom.task.prod.ServerProductionRunTask) "server" else "client"
            |        println("PROBE " + name + "\tside=" + side + "\tmods=" + task.mods.files.size + "\tdir=" + task.runDir.get().asFile.relativeTo(projectDir).path + "\tjvm=" + task.jvmArgs.get().joinToString("|") + "\tprogram=" + task.programArgs.get().joinToString("|") + "\tuntracked=" + (task as org.gradle.api.internal.TaskInternal).reasonNotToTrackState.isPresent)
            |    }
            |    val classPaths = listOf("compileClasspath", "runtimeClasspath", "addonRunRuntimeClasspath").flatMap { configurations.getByName(it).allDependencies }
            |    println("PROBE addon kotlin=" + pluginManager.hasPlugin("org.jetbrains.kotlin.jvm") + " cobblemon=" + classPaths.any { it.group == "com.cobblemon" })
            |}
            |""".trimMargin()
    }
}
