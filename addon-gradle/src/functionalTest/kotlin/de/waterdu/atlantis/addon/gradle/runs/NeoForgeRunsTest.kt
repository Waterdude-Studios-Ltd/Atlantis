package de.waterdu.atlantis.addon.gradle.runs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Tests the runs of the NeoForge cells in the hidden project `:addon-runs-neoforge`: the ModDevGradle server and client
 * runs of NeoForge cells, the NeoForge client runs of Arclight NeoForge cells, how the runs load the addon and the agent,
 * and that the hidden project does not build anything of its own.
 */
class NeoForgeRunsTest {

    /**
     * Checks that each selected NeoForge cell gets a server run and a client run, and each Arclight NeoForge cell a
     * client run only, with the names of [RunNames], the game folders of [RunFolders], `nogui` on the server and a quick
     * play of the cell's own port on the client. The server runs prepare the cell, record it as the active run and
     * extract the agent before they start; the client runs only prepare the cell. IntelliJ gets the same runs with the
     * same before-run tasks.
     */
    @Test
    fun theHiddenProjectHasRunsForTheSelectedCells() {
        val build = neoForgeBuild("neoforge-runs")
        build.settings = selecting(
            "cell(Platform.NEOFORGE, Integration.NONE)",
            "cell(Platform.NEOFORGE, Integration.PIXELMON)",
            "cell(Platform.ARCLIGHT_NEOFORGE, Integration.PIXELMON)",
            "cell(Platform.ARCLIGHT_NEOFORGE, Integration.VAULT)"
        )

        val output = build.run(":addon-runs-neoforge:tasks", "--all").output

        val runs = probes(output)
        assertEquals(
            setOf("addonServerNeoforgeNone", "addonClientNeoforgeNone", "addonServerNeoforgePixelmon", "addonClientNeoforgePixelmon", "addonClientArclightNeoforgePixelmon", "addonClientArclightNeoforgeVault"),
            runs.keys,
            "a server and a client per NeoForge cell, a client per Arclight NeoForge cell"
        )
        listOf("runAddonServerNeoforgeNone", "runAddonClientNeoforgeNone", "runAddonServerNeoforgePixelmon", "runAddonClientNeoforgePixelmon", "runAddonClientArclightNeoforgePixelmon", "runAddonClientArclightNeoforgeVault").forEach { task ->
            assertTrue("\n$task - " in output, "the hidden project has $task")
        }

        val server = runs.getValue("addonServerNeoforgeNone")
        assertEquals("server", server["type"])
        assertEquals("Addon Server (NeoForge, None)", server["ide"])
        assertEquals("run/neoforge-none/server", server["dir"])
        assertEquals("nogui", server["program"])
        assertEquals(setOf(":prepareAddonRunNeoforgeNone", ":recordActiveRunNeoforgeNone", ":addon-runs-neoforge:extractAtlantisAgent"), server.getValue("before").split('|').toSet())

        val client = runs.getValue("addonClientNeoforgeNone")
        assertEquals("client", client["type"])
        assertEquals("Addon Client (NeoForge, None)", client["ide"])
        assertEquals("run/neoforge-none/client", client["dir"])
        assertEquals("--quickPlayMultiplayer|127.0.0.1:25600", client["program"], "the client joins the port of its cell")
        assertEquals(":prepareAddonRunNeoforgeNone", client["before"], "the client prepares its cell and records no active run")

        val pixelmon = runs.getValue("addonClientNeoforgePixelmon")
        assertEquals("run/neoforge-pixelmon/client", pixelmon["dir"])
        assertEquals("--quickPlayMultiplayer|127.0.0.1:25602", pixelmon["program"])

        val arclightPixelmon = runs.getValue("addonClientArclightNeoforgePixelmon")
        assertEquals("client", arclightPixelmon["type"])
        assertEquals("Addon Client (Arclight NeoForge, Pixelmon)", arclightPixelmon["ide"])
        assertEquals("run/neoforge-pixelmon/client", arclightPixelmon["dir"], "the Arclight cell shares the client folder of NeoForge × Pixelmon")
        assertEquals("--quickPlayMultiplayer|127.0.0.1:25622", arclightPixelmon["program"], "the client joins the port of the Arclight cell")
        assertEquals(":prepareAddonRunArclightNeoforgePixelmon", arclightPixelmon["before"])

        val vault = runs.getValue("addonClientArclightNeoforgeVault")
        assertEquals("Addon Client (Arclight NeoForge, Vault)", vault["ide"])
        assertEquals("run/neoforge-none/client", vault["dir"], "Vault has no client part, so its client is the client with no integration")
        assertEquals("--quickPlayMultiplayer|127.0.0.1:25626", vault["program"])

        val serverRun = build.runAgain(":addon-runs-neoforge:runAddonServerNeoforgeNone", "--dry-run").output
        listOf(":prepareAddonRunNeoforgeNone", ":recordActiveRunNeoforgeNone", ":addon-runs-neoforge:extractAtlantisAgent").forEach { task ->
            assertTrue("$task SKIPPED" in serverRun, "the server task runs $task first: $serverRun")
        }
        val clientRun = build.runAgain(":addon-runs-neoforge:runAddonClientArclightNeoforgeVault", "--dry-run").output
        assertTrue(":prepareAddonRunArclightNeoforgeVault SKIPPED" in clientRun, clientRun)
        assertFalse(Regex("^:recordActiveRun\\S* SKIPPED", RegexOption.MULTILINE) in clientRun, "a client run records no active run: $clientRun")

        val sync = build.runAgain("help", "--dry-run", "-Didea.sync.active=true").output
        val ide = sync.lines().filter { it.startsWith("PROBE-IDE ") }.associate { line ->
            val parts = line.removePrefix("PROBE-IDE ").split('\t')
            parts[0] to parts.drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
        }
        val ideServer = ide["Addon Server (NeoForge, None)"] ?: throw AssertionError("IntelliJ has no NeoForge server run: $sync")
        assertEquals(build.dir.resolve("run/neoforge-none/server").canonicalPath, File(ideServer.getValue("dir")).canonicalPath)
        assertEquals(setOf(":prepareAddonRunNeoforgeNone", ":recordActiveRunNeoforgeNone", ":addon-runs-neoforge:extractAtlantisAgent"), ideServer.getValue("before").split(' ').toSet(), "the IDE server run records its cell before launch")
        val ideClient = ide["Addon Client (Arclight NeoForge, Vault)"] ?: throw AssertionError("IntelliJ has no Arclight NeoForge client run: $sync")
        assertEquals(":prepareAddonRunArclightNeoforgeVault", ideClient["before"])
        assertEquals(6, ide.size, "IntelliJ gets the six runs and no other: ${ide.keys}")
        val ideSync = build.runAgain(":addon-runs-neoforge:neoForgeIdeSync", "--dry-run").output
        assertTrue(":addon-runs-neoforge:neoForgeIdeSync SKIPPED" in ideSync, ideSync)
        assertFalse(":addon-runs-neoforge:extractAtlantisAgent SKIPPED" in ideSync, "the IDE sync of ModDevGradle does not extract the agent: $ideSync")
    }

    /**
     * Checks that a selection with only the NeoForge clients of Arclight NeoForge cells sets up no agent, because no
     * NeoForge server runs in the hidden project.
     */
    @Test
    fun clientsAloneSetUpNoAgent() {
        val build = neoForgeBuild("neoforge-clients-only")
        build.settings = selecting("cell(Platform.ARCLIGHT_NEOFORGE, Integration.NONE)")

        val output = build.run(":addon-runs-neoforge:tasks", "--all").output

        assertTrue("\nrunAddonClientArclightNeoforgeNone - " in output, output)
        assertFalse("extractAtlantisAgent" in output, "no agent task without a NeoForge server: $output")
    }

    /**
     * Checks that the runs of the hidden project use the base port and the server address of the Gradle properties:
     * the clients join the address that the servers bind.
     */
    @Test
    fun theRunsUseTheNetworkOfTheGradleProperties() {
        val build = neoForgeBuild("neoforge-network")
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.PIXELMON)", "cell(Platform.ARCLIGHT_NEOFORGE, Integration.NONE)")
        build.properties = "addon.runs.basePort=26000\naddon.runs.serverIp=192.168.0.5"

        val runs = probes(build.run("help").output)

        assertEquals("--quickPlayMultiplayer|192.168.0.5:26002", runs.getValue("addonClientNeoforgePixelmon")["program"])
        assertEquals("--quickPlayMultiplayer|192.168.0.5:26020", runs.getValue("addonClientArclightNeoforgeNone")["program"])
    }

    /**
     * Checks that a Kotlin addon, which applies the Kotlin plugin with a version as the style guide shows, builds with
     * the settings plugin, and that the Fabric dev server and the NeoForge server load its Kotlin classes as the dev
     * addon.
     */
    @Test
    fun aKotlinAddonRunsItsKotlinClasses() {
        val build = neoForgeBuild("kotlin-addon-runs")
        build.addonPluginRequest = "kotlin(\"jvm\") version \"2.2.20\"\n    id(\"de.waterdu.atlantis.addon\")"
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.NONE)", "cell(Platform.FABRIC, Integration.NONE)")
        build.build = FABRIC_DEV_PROBE
        build.files["src/main/kotlin/example/Example.kt"] = "package example\n\nobject Example {\n    const val ID = \"functional\"\n}\n"

        val output = build.run("classes").output

        val kotlinClasses = "${build.dir.canonicalPath}/build/classes/kotlin/main"
        assertTrue(File(kotlinClasses, "example/Example.class").isFile, "the build compiles the Kotlin source")
        val neoForge = probes(output).getValue("addonServerNeoforgeNone").getValue("dev").split(File.pathSeparator)
        assertTrue(kotlinClasses in neoForge, "the NeoForge server loads the Kotlin classes: $neoForge")
        val fabric = output.lines().firstOrNull { it.startsWith("PROBE-FABRIC-DEV ") } ?: throw AssertionError("No probe of the Fabric dev server: $output")
        val dev = fabric.removePrefix("PROBE-FABRIC-DEV ").split('|').single { it.startsWith("-Datlantis.trident.dev=") }
        assertTrue(kotlinClasses in dev.substringAfter('=').split(File.pathSeparator), "the Fabric dev server loads the Kotlin classes: $dev")
    }

    /**
     * Checks that the server runs load the addon as the dev addon from the output folders of the addon project, with
     * the agent extracted from the universal jar and Trident's hotswap properties; that the addon is not on the class
     * path of the hidden project; that building the classes of the runs' source set builds the addon's classes and resources
     * and not its jar; and that with hotswap off the server gets no agent.
     */
    @Test
    fun theDevAddonPathsPointAtTheAddonsOutputs() {
        val build = neoForgeBuild("neoforge-dev-addon")
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.COBBLEMON)")

        val output = build.run("help").output

        val dir = build.dir.canonicalPath
        val hidden = build.dir.resolve(AddonSettingsPlugin.NEOFORGE_RUNS_DIR).canonicalPath
        val server = probes(output).getValue("addonServerNeoforgeCobblemon")
        assertEquals("$dir/build/classes/java/main${File.pathSeparator}$dir/build/resources/main", server["dev"], "the dev addon comes from the output folders")
        val jvm = server.getValue("jvm").split('|')
        assertTrue("-javaagent:$hidden/build/atlantis-agent/atlantis-agent.jar" in jvm, "the server loads the agent-only jar: $jvm")
        assertTrue("-Datlantis.trident.hotswap.enabled=true" in jvm, "$jvm")
        assertTrue("-Datlantis.trident.watch=true" in jvm, "$jvm")
        assertTrue("PROBE-CLASSPATH project=false" in output, "the addon is not on the class path of the hidden project: $output")

        val classes = build.runAgain(":addon-runs-neoforge:runsClasses", "--dry-run").output
        assertTrue(Regex("^:compileJava SKIPPED", RegexOption.MULTILINE) in classes && Regex("^:processResources SKIPPED", RegexOption.MULTILINE) in classes, "the hidden classes build the addon: $classes")
        assertFalse(Regex("^:jar SKIPPED", RegexOption.MULTILINE) in classes, "the hidden classes do not build the addon's jar: $classes")

        build.build = "addon { hotswap { enabled = false } }"
        val off = probes(build.run("help").output).getValue("addonServerNeoforgeCobblemon")
        assertFalse("javaagent" in off.getValue("jvm"), "without hotswap the server loads no agent: $off")
        assertFalse("hotswap" in off.getValue("jvm"), "without hotswap the server turns no hotswap on: $off")
        assertFalse("extractAtlantisAgent" in off.getValue("before"), "without hotswap no agent is extracted: $off")

        build.build = "addon { hotswap { jbr = true } }"
        build.settings += """
            |
            |gradle.projectsEvaluated {
            |    val launcher = rootProject.project(":addon-runs-neoforge").tasks.named("runAddonServerNeoforgeCobblemon", JavaExec::class.java).get().javaLauncher.get().metadata
            |    println("PROBE-JBR vendor=" + launcher.vendor + " java=" + launcher.languageVersion)
            |}
            """.trimMargin()
        val jbr = build.run("help").output
        assertTrue("-XX:+AllowEnhancedClassRedefinition" in probes(jbr).getValue("addonServerNeoforgeCobblemon").getValue("jvm").split('|'), "with jbr the server allows enhanced class redefinition: $jbr")
        assertTrue("PROBE-JBR vendor=JetBrains java=21" in jbr, "with jbr the server task runs on a JetBrains Runtime: $jbr")
    }

    /**
     * Checks that a broken build script of the addon fails with its own error, and not with one of the hidden project,
     * also when Gradle applies the hidden project's plugin before it evaluates the addon project.
     */
    @Test
    fun aBrokenAddonBuildScriptGivesItsOwnError() {
        val build = neoForgeBuild("neoforge-broken-addon")
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.NONE)") + """
            |
            |gradle.allprojects {
            |    tasks.withType(JavaExec::class.java).configureEach { }
            |}
            """.trimMargin()
        build.build = "throw GradleException(\"the script of the addon is broken\")"

        val output = build.fail("help", "--continue").output

        assertTrue("the script of the addon is broken" in output, output)
        assertFalse("The hidden NeoForge run project" in output, "the hidden project adds no error of its own: $output")
    }

    /**
     * Checks that `addon.pixelmon.jar` puts the local jar into the `mods` folders of a Pixelmon cell, that nothing
     * downloads Pixelmon, and that a file that does not exist fails with the name of the property.
     */
    @Test
    fun aLocalPixelmonJarReplacesTheDownload() {
        val build = neoForgeBuild("neoforge-pixelmon-override")
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.PIXELMON)")
        build.properties = "addon.pixelmon.jar=libs/MyPixelmon.jar"
        build.files["libs/MyPixelmon.jar"] = "a local Pixelmon"

        build.run("prepareAddonRunNeoforgePixelmon")

        listOf("server", "client").forEach { side ->
            assertEquals(setOf("atlantis-10.0.0+1.21.1.jar", "MyPixelmon.jar"), build.dir.resolve("run/neoforge-pixelmon/$side/mods").list()?.toSet(), "the $side gets the local jar")
        }

        build.files.remove("libs/MyPixelmon.jar")
        val missing = build.fail("prepareAddonRunNeoforgePixelmon").output
        assertTrue(Regex("The Gradle property addon\\.pixelmon\\.jar names .*MyPixelmon\\.jar, which does not exist") in missing, missing)
    }

    /**
     * Checks that the NeoForge client runs, of a NeoForge cell and of an Arclight NeoForge cell, load the addon as the
     * dev addon from the output folders of `main` and `client` and the folder of the list of client classes, through the
     * `addonClientElements` configuration of the addon project, with Trident's file watcher off, and that building the
     * classes of the runs builds the client classes and their list.
     */
    @Test
    fun aNeoForgeClientLoadsTheClientPart() {
        val build = neoForgeClientBuild("neoforge-client-part")
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.NONE)", "cell(Platform.ARCLIGHT_NEOFORGE, Integration.NONE)")

        val output = build.run("help").output

        val dir = build.dir.canonicalPath
        val dev = listOf("build/classes/java/main", "build/resources/main", "build/classes/java/client", "build/resources/client", "build/generated/atlantis/clientClasses")
            .joinToString(File.pathSeparator) { "$dir/$it" }
        listOf("addonClientNeoforgeNone", "addonClientArclightNeoforgeNone").forEach { name ->
            val client = probes(output).getValue(name)
            assertEquals(dev, client["dev"], "$name loads main, client and the list")
            assertEquals("false", client["watch"], "$name does not watch the dev addon")
        }

        val classes = build.runAgain(":addon-runs-neoforge:runsClasses", "--dry-run").output
        listOf(":compileClientJava", ":processClientResources", ":generateClientClasses").forEach { task ->
            assertTrue(Regex("^$task SKIPPED", RegexOption.MULTILINE) in classes, "the hidden classes run $task: $classes")
        }
        assertFalse(Regex("^:jar SKIPPED", RegexOption.MULTILINE) in classes, "the hidden classes do not build the addon's jar: $classes")
    }

    /**
     * Checks that the NeoForge server of an addon with a client part loads only `main`, with Trident's file watcher as
     * the hotswap settings give it, and that it builds the list of client classes first, so that its checks fail the
     * run too.
     */
    @Test
    fun aNeoForgeServerLoadsOnlyMain() {
        val build = neoForgeClientBuild("neoforge-server-main")
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.NONE)")

        val output = build.run("help").output

        val dir = build.dir.canonicalPath
        val server = probes(output).getValue("addonServerNeoforgeNone")
        assertEquals("$dir/build/classes/java/main${File.pathSeparator}$dir/build/resources/main", server["dev"], "the server loads main only")
        assertEquals("", server["watch"], "the server gets no watch property of the client runs")
        assertTrue("-Datlantis.trident.watch=true" in server.getValue("jvm").split('|'), "$server")

        val dryRun = build.runAgain(":addon-runs-neoforge:runAddonServerNeoforgeNone", "--dry-run").output
        assertTrue(Regex("^:generateClientClasses SKIPPED", RegexOption.MULTILINE) in dryRun, "the server run checks the client classes first: $dryRun")
    }

    /**
     * Checks that `jar`, `assemble`, `build`, `check`, `test` and `clean` of the build run no task of the hidden project
     * that sets up NeoForge, that `build` runs no task of the hidden project but its empty `build`, and that `clean` does
     * not delete the hidden project's files.
     */
    @Test
    fun buildingTheAddonDoesNotBuildTheHiddenProject() {
        val build = neoForgeBuild("neoforge-build")
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.NONE)")
        build.run("help")

        listOf("jar", "assemble", "build", "check", "test", "clean").forEach { task ->
            val output = build.runAgain(task, "--dry-run").output
            NEOFORGE_SETUP.forEach { setup ->
                assertFalse(Regex("^:addon-runs-neoforge:$setup SKIPPED$", RegexOption.MULTILINE) in output, "$task does not run :addon-runs-neoforge:$setup: $output")
            }
            assertFalse(Regex("^:addon-runs-neoforge:\\S*[Rr]uns\\S* SKIPPED$", RegexOption.MULTILINE) in output, "$task builds nothing of the runs: $output")
            if (task == "build") {
                val hiddenTasks = Regex("^(:addon-runs-neoforge:\\S+) SKIPPED$", RegexOption.MULTILINE).findAll(output).map { it.groupValues[1] }.toSet()
                assertEquals(setOf(":addon-runs-neoforge:build"), hiddenTasks, "build runs no task of the hidden project but its empty build: $output")
            }
        }

        val serverRun = build.runAgain(":addon-runs-neoforge:runAddonServerNeoforgeNone", "--dry-run").output
        assertTrue(":addon-runs-neoforge:createMinecraftArtifacts SKIPPED" in serverRun, "the runs still set up NeoForge: $serverRun")

        val marker = build.dir.resolve(AddonSettingsPlugin.NEOFORGE_RUNS_DIR).resolve("build/keep.txt")
        marker.parentFile.mkdirs()
        marker.writeText("kept")
        val clean = build.runAgain("clean").output
        assertTrue(":addon-runs-neoforge:clean SKIPPED" in clean, clean)
        assertTrue(marker.isFile, "clean keeps the files of the hidden project")
    }

    /**
     * Checks that an addon build script that evaluates the hidden project during its own evaluation fails with a message
     * that names the cause, because the hidden project would have no IDE runs.
     */
    @Test
    fun evaluatingTheHiddenProjectFirstFails() {
        val build = neoForgeBuild("neoforge-evaluation-order")
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.NONE)")
        build.build = "evaluationDependsOnChildren()"

        val output = build.fail("help").output

        assertTrue("The hidden NeoForge run project was evaluated before the addon project, so it has no runs. Remove evaluationDependsOnChildren() or evaluationDependsOn(\":addon-runs-neoforge\")" in output, output)
    }

    /**
     * Checks that the runs are complete when a block for all projects, such as one in an init script, makes Gradle apply
     * the hidden project's plugin before it evaluates the addon project.
     */
    @Test
    fun theRunsWaitForTheAddonProject() {
        val build = neoForgeBuild("neoforge-all-projects")
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.NONE)") + """
            |
            |gradle.allprojects {
            |    tasks.withType(JavaExec::class.java).configureEach { }
            |}
            """.trimMargin()

        val output = build.run("help").output

        val server = probes(output).getValue("addonServerNeoforgeNone")
        assertEquals(setOf(":prepareAddonRunNeoforgeNone", ":recordActiveRunNeoforgeNone", ":addon-runs-neoforge:extractAtlantisAgent"), server.getValue("before").split('|').toSet())
        assertTrue("-Datlantis.trident.hotswap.enabled=true" in server.getValue("jvm"), "$server")
    }

    /**
     * Checks that the hidden project reads its versions from the settings plugin, which reads the `addon.*` Gradle
     * properties, and not from the properties of the projects, which also hold the extra properties of the addon
     * project.
     */
    @Test
    fun theHiddenProjectReadsVersionsFromTheSettings() {
        val build = neoForgeBuild("neoforge-versions")
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.NONE)")
        build.build = "extra[\"addon.neoforge\"] = \"21.1.999\""

        val output = build.run("help").output

        assertTrue("PROBE-NEOFORGE 21.1.265" in output, "the hidden project uses the NeoForge version of the settings: $output")
    }

    /**
     * Makes an addon build with the imports of the cell model and of ModDevGradle.
     *
     * @param name the name of the folder of the build
     * @return the build
     */
    private fun neoForgeBuild(name: String): AddonBuild = AddonBuild(name).apply {
        settingsImports = IMPORTS
        files["src/main/resources/addon.json"] = """{"id": "functional", "version": "1.0.0"}"""
    }

    /**
     * Makes an addon build with a client part, `"client": "optional"` and one client class, and the imports of the cell
     * model and of ModDevGradle.
     *
     * @param name the name of the folder of the build
     * @return the build
     */
    private fun neoForgeClientBuild(name: String): AddonBuild = neoForgeBuild(name).apply {
        files["src/main/resources/addon.json"] = """{"id": "functional", "version": "1.0.0", "client": "optional"}"""
        files["src/main/java/example/Example.java"] = "package example;\n\npublic final class Example {\n}\n"
        files["src/client/java/example/ExampleClient.java"] = "package example;\n\npublic final class ExampleClient {\n}\n"
    }

    /**
     * Gives the settings lines that select cells and print the probes of the hidden project.
     *
     * @param cells the lines in `addonRuns { }`
     * @return the lines
     */
    private fun selecting(vararg cells: String): String = """
        |addonRuns {
        |    ${cells.joinToString("\n    ")}
        |}
        |
        |$PROBE
        """.trimMargin()

    /**
     * Reads the probe lines of the runs of the hidden project.
     *
     * @param output the output of the build
     * @return the values of each run, by the name of the run and then by key
     */
    private fun probes(output: String): Map<String, Map<String, String>> = output.lines().filter { it.startsWith("PROBE-RUN ") }.associate { line ->
        val parts = line.removePrefix("PROBE-RUN ").split('\t')
        parts[0] to parts.drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    private companion object {
        val NEOFORGE_SETUP = listOf("createMinecraftArtifacts", "downloadAssets", "neoForgeIdeSync")

        val FABRIC_DEV_PROBE = """
            |gradle.projectsEvaluated {
            |    val loom = rootProject.extensions.getByType(net.fabricmc.loom.api.LoomGradleExtensionAPI::class.java)
            |    println("PROBE-FABRIC-DEV " + loom.runs.getByName("addonServerFabricNone").vmArgs.joinToString("|"))
            |}
            |""".trimMargin()

        const val IMPORTS = """
            import de.waterdu.atlantis.addon.gradle.runs.Integration
            import de.waterdu.atlantis.addon.gradle.runs.Platform
            import net.neoforged.moddevgradle.dsl.NeoForgeExtension
        """

        val PROBE = """
            |gradle.lifecycle.afterProject {
            |    if (path == ":addon-runs-neoforge") {
            |        val neoForge = extensions.getByType(NeoForgeExtension::class.java)
            |        println("PROBE-NEOFORGE " + neoForge.version)
            |        neoForge.runs.forEach { run ->
            |            println("PROBE-RUN " + run.name + "\ttype=" + run.type.get() + "\tide=" + run.ideName.get() + "\tdir=" + run.gameDirectory.get().asFile.relativeTo(rootDir).path + "\tprogram=" + run.programArguments.get().joinToString("|") + "\tjvm=" + run.jvmArguments.get().joinToString("|") + "\tdev=" + run.systemProperties.get()["atlantis.trident.dev"].orEmpty() + "\twatch=" + run.systemProperties.get()["atlantis.trident.watch"].orEmpty() + "\tbefore=" + run.tasksBefore.joinToString("|") { it.get().path })
            |        }
            |        val classPath = configurations.getByName("runtimeClasspath").allDependencies
            |        println("PROBE-CLASSPATH project=" + classPath.any { it is org.gradle.api.artifacts.ProjectDependency })
            |    }
            |}
            |
            |gradle.projectsEvaluated {
            |    val idea = rootProject.extensions.findByType(org.gradle.plugins.ide.idea.model.IdeaModel::class.java)?.project
            |    if (idea != null) {
            |        val ideaSettings = (idea as ExtensionAware).extensions.getByType(org.jetbrains.gradle.ext.ProjectSettings::class.java)
            |        val ideaRuns = (ideaSettings as ExtensionAware).extensions.getByType(org.jetbrains.gradle.ext.RunConfigurationContainer::class.java)
            |        ideaRuns.withType(org.jetbrains.gradle.ext.Application::class.java).forEach { run ->
            |            val before = run.beforeRun.map { it.toMap() }.firstOrNull { it["type"] == "gradleTask" }?.get("taskName") ?: ""
            |            println("PROBE-IDE " + run.name + "\tdir=" + run.workingDirectory + "\tbefore=" + before)
            |        }
            |    }
            |}
            """.trimMargin()
    }
}
