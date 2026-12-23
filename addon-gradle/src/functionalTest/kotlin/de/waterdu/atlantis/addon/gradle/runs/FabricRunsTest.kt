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
     * cell's port, and the prepare task of the cell before both runs. The IntelliJ server run prepares the cell and
     * records it in one step before launch, so that an IntelliJ start prepares the game folders.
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
        assertTrue("name=\"Addon Server (Fabric, None)\"" in server, server)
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
        assertTrue("name=\"Addon Client (Fabric, None)\"" in client, client)
        assertEquals("--quickPlayMultiplayer 127.0.0.1:25610", option(client, "PROGRAM_PARAMETERS"), "the client joins the port of the cell")
        assertEquals("\$PROJECT_DIR\$/run/fabric-none/client/", option(client, "WORKING_DIRECTORY"))
        val steps = Regex("<option[^>]*name=\"Gradle.BeforeRunTask\"[^>]*>").findAll(server).map { it.value }.toList()
        assertEquals(1, steps.size, "one Gradle step: $server")
        assertTrue("tasks=\":prepareAddonRunFabricNone :recordActiveRunFabricNone\"" in steps.single(), "the IDE server run prepares and records its cell before launch: $server")
        assertFalse("Gradle.BeforeRunTask" in client, "the IDE client run records no cell: $client")

        val dryRun = build.runAgain(SERVER_TASK, CLIENT_TASK, "--dry-run").output
        assertTrue(":prepareAddonRunFabricNone SKIPPED" in dryRun, "the runs prepare the cell first: $dryRun")
        assertTrue(":recordActiveRunFabricNone SKIPPED" in dryRun, "the server run records its cell first: $dryRun")
        assertTrue(":$SERVER_TASK SKIPPED" in dryRun && ":$CLIENT_TASK SKIPPED" in dryRun, dryRun)
    }

    /**
     * Checks that with `jbr`, the server run of Fabric × None allows enhanced class redefinition and its task runs on a
     * JetBrains Runtime.
     */
    @Test
    fun theDevServerCanUseAJetBrainsRuntime() {
        val build = AddonBuild("fabric-none-jbr")
        build.build = """
            |addon { hotswap { jbr = true } }
            |
            |gradle.projectsEvaluated {
            |    val launcher = tasks.named<JavaExec>("$SERVER_TASK").get().javaLauncher.get().metadata
            |    println("PROBE-JBR vendor=" + launcher.vendor + " java=" + launcher.languageVersion)
            |    println("PROBE-VM " + project.extensions.getByType(net.fabricmc.loom.api.LoomGradleExtensionAPI::class.java).runs.getByName("addonServerFabricNone").vmArgs.joinToString("|"))
            |}
            """.trimMargin()

        val output = build.run("help").output

        assertTrue("PROBE-JBR vendor=JetBrains java=21" in output, "the task runs on a JetBrains Runtime: $output")
        val vmArgs = output.lines().first { it.startsWith("PROBE-VM ") }.removePrefix("PROBE-VM ").split('|')
        assertTrue("-XX:+AllowEnhancedClassRedefinition" in vmArgs, "$vmArgs")
    }

    /**
     * Checks that without hotswap, the server run of Fabric × None still loads the dev addon, but gets no agent and no
     * argument that turns hotswap or the file watcher on.
     */
    @Test
    fun theDevServerHasNoAgentWithoutHotswap() {
        val build = AddonBuild("fabric-none-no-hotswap")
        build.build = "addon { hotswap { enabled = false } }"

        build.run("help", "-Didea.sync.active=true")

        val vmArgs = arguments(option(build.dir.resolve(RUN_CONFIGURATIONS).resolve(SERVER_XML).readText(), "VM_PARAMETERS"))
        assertTrue(vmArgs.any { it.startsWith("-Datlantis.trident.dev=") }, "the server loads the dev addon: $vmArgs")
        assertFalse(vmArgs.any { it.startsWith("-javaagent:") }, "the server loads no agent: $vmArgs")
        assertFalse(vmArgs.any { it.startsWith("-Datlantis.trident.hotswap") || it == "-Datlantis.trident.watch=true" }, "the server turns no hotswap on: $vmArgs")
    }

    /**
     * Checks that the Fabric dev client runs on the `addonRunClient` source set and loads the addon as the dev addon
     * from the output folders of `main` and `client` and the folder of the list of client classes, with Trident's file
     * watcher off, and that the client run builds the client classes and their list first.
     */
    @Test
    fun aFabricClientLoadsTheClientPart() {
        val build = clientAddon("fabric-client-part")

        build.run("help", "-Didea.sync.active=true")

        val client = build.dir.resolve(RUN_CONFIGURATIONS).resolve(CLIENT_XML).readText()
        val dir = build.dir.canonicalPath
        assertTrue(Regex("<module name=\"functional-addon.addonRunClient\"\\s*/>") in client, client)
        val vmArgs = arguments(option(client, "VM_PARAMETERS"))
        val dev = listOf("build/classes/java/main", "build/resources/main", "build/classes/java/client", "build/resources/client", "build/generated/atlantis/clientClasses")
            .joinToString(File.pathSeparator) { "$dir/$it" }
        assertTrue("-Datlantis.trident.dev=$dev" in vmArgs, "the client loads main, client and the list: $vmArgs")
        assertTrue("-Datlantis.trident.watch=false" in vmArgs, "the client does not watch the dev addon: $vmArgs")
        assertFalse(vmArgs.any { it.startsWith("-javaagent:") }, "the client loads no agent: $vmArgs")

        val dryRun = build.runAgain(CLIENT_TASK, "--dry-run").output
        listOf(":compileClientJava", ":processClientResources", ":generateClientClasses", ":prepareAddonRunFabricNone").forEach { task ->
            assertTrue("$task SKIPPED" in dryRun, "the client run runs $task first: $dryRun")
        }
    }

    /**
     * Checks that the dev clients of the Arclight Fabric cells load the client part from the output folders too, with
     * Trident's file watcher off.
     */
    @Test
    fun anArclightFabricClientLoadsTheClientPart() {
        val build = clientAddon("arclight-fabric-client-part")
        build.settingsImports = IMPORTS
        build.settings = """
            |addonRuns {
            |    cell(Platform.ARCLIGHT_FABRIC, Integration.NONE)
            |    cell(Platform.ARCLIGHT_FABRIC, Integration.VAULT)
            |}
            """.trimMargin()

        build.run("help", "-Didea.sync.active=true")

        val dir = build.dir.canonicalPath
        val dev = listOf("build/classes/java/main", "build/resources/main", "build/classes/java/client", "build/resources/client", "build/generated/atlantis/clientClasses")
            .joinToString(File.pathSeparator) { "$dir/$it" }
        for (name in listOf("Addon_Client__Arclight_Fabric__None_.xml", "Addon_Client__Arclight_Fabric__Vault_.xml")) {
            val vmArgs = arguments(option(build.dir.resolve(RUN_CONFIGURATIONS).resolve(name).readText(), "VM_PARAMETERS"))
            assertTrue("-Datlantis.trident.dev=$dev" in vmArgs, "$name loads main, client and the list: $vmArgs")
            assertTrue("-Datlantis.trident.watch=false" in vmArgs, "$name does not watch the dev addon: $vmArgs")
        }
    }

    /**
     * Checks that an extra mod that the addon has only on `modClientImplementation` goes into the `mods` of the dev
     * server, whose class path does not have it, and not into those of the client, whose class path has it.
     */
    @Test
    fun aClientModOfTheAddonIsInstalledOnTheDevServer() {
        val module = "net.fabricmc.fabric-api:fabric-key-binding-api-v1:1.0.47+0af3f5a719"
        val build = clientAddon("fabric-client-extra-mod")
        build.settingsImports = IMPORTS
        build.settings = """
            |addonRuns {
            |    cell(Platform.FABRIC, Integration.NONE)
            |    extraMods({ it.platform == Platform.FABRIC }, "$module")
            |}
            """.trimMargin()
        build.build = """
            |dependencies {
            |    "modClientImplementation"("$module")
            |}
            |""".trimMargin()

        build.run("prepareAddonRunFabricNone")

        val jar = "fabric-key-binding-api-v1-1.0.47+0af3f5a719.jar"
        assertTrue(build.dir.resolve("run/fabric-none/server/mods/$jar").isFile, "the server gets the mod in mods")
        assertFalse(build.dir.resolve("run/fabric-none/client/mods/$jar").exists(), "the client has the mod on its class path")
    }

    /**
     * Checks that the Fabric dev server of an addon with a client part loads only `main`, and that it still builds the
     * list of client classes first, so that its checks fail the run too, and `addonReload` does the same.
     */
    @Test
    fun aFabricServerLoadsOnlyMain() {
        val build = clientAddon("fabric-server-main")

        build.run("help", "-Didea.sync.active=true")

        val server = build.dir.resolve(RUN_CONFIGURATIONS).resolve(SERVER_XML).readText()
        val dir = build.dir.canonicalPath
        assertTrue(Regex("<module name=\"functional-addon.addonRun\"\\s*/>") in server, server)
        val vmArgs = arguments(option(server, "VM_PARAMETERS"))
        assertTrue("-Datlantis.trident.dev=$dir/build/classes/java/main${File.pathSeparator}$dir/build/resources/main" in vmArgs, "the server loads main only: $vmArgs")
        assertTrue("-Datlantis.trident.watch=true" in vmArgs, "$vmArgs")

        val dryRun = build.runAgain(SERVER_TASK, "--dry-run").output
        assertTrue(":generateClientClasses SKIPPED" in dryRun, "the server run checks the client classes first: $dryRun")

        val reload = build.runAgain("addonReload", "--dry-run").output
        assertTrue(":generateClientClasses SKIPPED" in reload, "addonReload checks the client classes first: $reload")
    }

    /**
     * Checks that a mod that Loom splits, here a module of Fabric API on `modImplementation`, puts its client half on
     * the class path of the dev client and not on that of the dev server, that the client class path has the client
     * classes of Minecraft, and that the addon's own output folders are on neither class path.
     */
    @Test
    fun aSplitModReachesTheDevClient() {
        val build = clientAddon("fabric-split-mod")
        build.build = """
            |dependencies {
            |    "modImplementation"(fabricApi.module("fabric-key-binding-api-v1", "0.116.17+1.21.1"))
            |}
            |
            |afterEvaluate {
            |    listOf("addonRun", "addonRunClient").forEach { name ->
            |        val files = sourceSets.getByName(name).runtimeClasspath.files
            |        println("PROBE-CLASSPATH " + name + "\t" + files.joinToString("|") { it.invariantSeparatorsPath })
            |    }
            |}
            |""".trimMargin()

        val output = build.run("help").output

        val dir = build.dir.canonicalFile.invariantSeparatorsPath
        val client = classPath(output, "addonRunClient")
        val server = classPath(output, "addonRun")
        val clientHalf = Regex("/fabric-key-binding-api-v1-[^/]*-client-[^/]*\\.jar$")
        assertTrue(client.any { clientHalf.containsMatchIn(it) }, "the client half of the split mod is on the client: $client")
        assertFalse(server.any { clientHalf.containsMatchIn(it) }, "the client half is not on the server: $server")
        assertTrue(client.any { "/minecraft-clientOnly-" in it }, "the client classes of Minecraft are on the client: $client")
        assertFalse(server.any { "/minecraft-clientOnly-" in it }, "the client classes of Minecraft are not on the server: $server")
        listOf(client, server).forEach { paths ->
            val addon = listOf("classes/java/main", "classes/java/client", "resources/main", "resources/client", "generated/atlantis/clientClasses").map { "$dir/build/$it" }
            assertFalse(paths.any { it in addon }, "the addon is never on a run class path: $paths")
        }
    }

    /**
     * Checks that a sync deletes an unchanged Fabric dev client run that runs the module of an older plugin, so that
     * Loom writes it again with the module of the client part, and that it keeps a changed one with a message.
     */
    @Test
    fun anOldFabricClientRunIsWrittenAgain() {
        val build = clientAddon("fabric-client-module")
        build.run("help", "-Didea.sync.active=true")
        val configs = build.dir.resolve(RUN_CONFIGURATIONS)
        val client = configs.resolve(CLIENT_XML)
        val tracking = build.dir.resolve(".gradle/addon-runs/run-configurations.properties")
        client.writeText(client.readText().replace("functional-addon.addonRunClient", "functional-addon.addonRun"))
        TrackedRuns.read(tracking).apply { record(client) }.write()

        val output = build.runAgain("help", "-Didea.sync.active=true").output

        assertTrue("Deleted $CLIENT_XML, which runs the module functional-addon.addonRun, so that Loom writes it again with functional-addon.addonRunClient." in output, output)
        assertTrue(Regex("<module name=\"functional-addon.addonRunClient\"\\s*/>") in client.readText(), client.readText())

        client.writeText(client.readText().replace("functional-addon.addonRunClient", "functional-addon.addonRun").replace("--quickPlayMultiplayer", "--width 1280 --quickPlayMultiplayer"))
        val kept = build.runAgain("help", "-Didea.sync.active=true").output

        assertTrue("$CLIENT_XML runs the module functional-addon.addonRun, but the client runs functional-addon.addonRunClient. Delete it and sync again, or change its module." in kept, kept)
        assertTrue("--width 1280" in client.readText(), "the changed run stays")
    }

    /**
     * Checks that the Fabric production client loads the addon as its jar, with Trident's file watcher off, and builds
     * the jar first.
     */
    @Test
    fun theProductionClientLoadsTheJar() {
        val build = AddonBuild("fabric-production-client")
        build.settingsImports = IMPORTS
        build.settings = """
            |addonRuns {
            |    cell(Platform.FABRIC, Integration.COBBLEMON)
            |}
            """.trimMargin()
        build.build = FAKE_COBBLEMON + PRODUCTION_PROBE.replace("\"$CLIENT_ARCLIGHT\"", "")
        build.files.putAll(fakeCobblemon())

        val output = build.run("help").output

        val client = probe(output, CLIENT_COBBLEMON)
        val jvmArgs = client.getValue("jvm").split('|')
        assertTrue("-Datlantis.trident.dev=${build.dir.canonicalPath}/build/libs/functional-addon.jar" in jvmArgs, "the client loads the addon as its jar: $jvmArgs")
        assertTrue("-Datlantis.trident.watch=false" in jvmArgs, "the client does not watch the dev addon: $jvmArgs")

        val dryRun = build.runAgain(CLIENT_COBBLEMON, "--dry-run").output
        assertTrue(":jar SKIPPED" in dryRun, "the client builds the addon's jar first: $dryRun")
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
        assertEquals("true", client["untracked"], "the client starts each time, never up to date")

        val arclight = probe(output, CLIENT_ARCLIGHT)
        assertEquals("client", arclight["side"])
        assertEquals("0", arclight["mods"])
        assertEquals("run/fabric-cobblemon/client", arclight["dir"], "the Arclight cell shares the client folder of Fabric × Cobblemon")
        assertEquals("--quickPlayMultiplayer|127.0.0.1:25634", arclight["program"], "the client joins the port of the Arclight cell")
        val arclightArgs = arclight.getValue("jvm").split('|')
        assertTrue("-Datlantis.trident.dev=$dir/build/libs/functional-addon.jar" in arclightArgs, "the client loads the addon as its jar: $arclightArgs")
        assertTrue("-Datlantis.trident.watch=false" in arclightArgs, "the client does not watch the dev addon: $arclightArgs")

        assertTrue("PROBE addon kotlin=false cobblemon=false" in output, "the addon's own build has no Kotlin plugin and no Cobblemon: $output")

        val configs = build.dir.resolve(RUN_CONFIGURATIONS)
        val serverConfig = configs.resolve("Addon_Server__Fabric__Cobblemon_.xml").readText()
        assertTrue("name=\"Addon Server (Fabric, Cobblemon)\" type=\"GradleRunConfiguration\"" in serverConfig, serverConfig)
        assertTrue("<option value=\":$SERVER_COBBLEMON\" />" in serverConfig, serverConfig)
        assertTrue("<option value=\":$CLIENT_COBBLEMON\" />" in configs.resolve("Addon_Client__Fabric__Cobblemon_.xml").readText())
        assertTrue("<option value=\":$CLIENT_ARCLIGHT\" />" in configs.resolve("Addon_Client__Arclight_Fabric__Cobblemon_.xml").readText())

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
        assertEquals(setOf("Addon_Server__Fabric__Cobblemon_.xml", "Addon_Client__Fabric__Cobblemon_.xml"), cobblemon.dir.resolve(RUN_CONFIGURATIONS).list()?.toSet(), "Loom's default runs get no run configurations")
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
     * Checks that the first sync after the run names got a capital "Addon" deletes the run configurations with the
     * lowercase names, also when the marker of the plugin before them lists the older names, so that Loom writes the
     * new ones. A run configuration with an older name that the marker lists stays.
     */
    @Test
    fun lowercaseRunConfigurationsAreRemovedOnce() {
        val build = AddonBuild("lowercase-run-configurations")
        build.files["build/addon/old-run-configurations-removed"] = "Addon_Server.xml, Addon_Client.xml, Tine_Server.xml, Tine_Client.xml are deleted.\n"
        build.files["$RUN_CONFIGURATIONS/Addon_Server.xml"] = "<component name=\"ProjectRunConfigurationManager\" />\n"
        listOf("addon_Server__Fabric__None_.xml", "addon_Client__Fabric__None_.xml", "addon_Server__Arclight_Fabric__Vault_.xml").forEach {
            build.files["$RUN_CONFIGURATIONS/$it"] = "<component name=\"ProjectRunConfigurationManager\">\n  <configuration name=\"addon\" type=\"Application\">\n  </configuration>\n</component>\n"
        }

        build.run("help", "-Didea.sync.active=true")

        val configs = build.dir.resolve(RUN_CONFIGURATIONS)
        assertEquals(setOf("Addon_Server.xml", SERVER_XML, CLIENT_XML), configs.list()?.toSet(), "the lowercase files are gone, and the marker keeps Addon_Server.xml")
        assertTrue("name=\"Addon Server (Fabric, None)\"" in configs.resolve(SERVER_XML).readText(), "Loom writes the new run")
        assertTrue("addon_Server__Fabric__None_.xml" in build.dir.resolve("build/addon/old-run-configurations-removed").readLines())
    }

    /**
     * Checks that a sync deletes the run configurations that the plugin and Loom wrote for a cell that is no longer
     * selected, if they did not change, and keeps a changed one, the run configurations of the selected cell and the
     * author's own. The record survives several syncs, in which Loom writes the run configurations that the plugin
     * patched again in its own form, and a `clean`.
     */
    @Test
    fun runConfigurationsOfDeselectedCellsAreRemoved() {
        val build = AddonBuild("deselected-run-configurations")
        build.settingsImports = IMPORTS
        build.settings = """
            |addonRuns {
            |    cell(Platform.FABRIC, Integration.NONE)
            |    cell(Platform.ARCLIGHT_FABRIC, Integration.NONE)
            |    cell(Platform.ARCLIGHT_FABRIC, Integration.VAULT)
            |}
            """.trimMargin()
        build.files["$RUN_CONFIGURATIONS/Mine.xml"] = "<component name=\"ProjectRunConfigurationManager\" />\n"

        build.run("help", "-Didea.sync.active=true")
        repeat(3) { build.runAgain("help", "-Didea.sync.active=true") }
        val configs = build.dir.resolve(RUN_CONFIGURATIONS)
        val arclight = setOf("Addon_Server__Arclight_Fabric__None_.xml", "Addon_Client__Arclight_Fabric__None_.xml", "Addon_Server__Arclight_Fabric__Vault_.xml", "Addon_Client__Arclight_Fabric__Vault_.xml")
        assertEquals(setOf("Mine.xml", SERVER_XML, CLIENT_XML) + arclight, configs.list()?.toSet())
        val changed = configs.resolve("Addon_Client__Arclight_Fabric__Vault_.xml")
        changed.writeText(changed.readText().replace("--quickPlayMultiplayer", "--width 1280 --quickPlayMultiplayer"))

        build.runAgain("clean")
        val settings = build.dir.resolve("settings.gradle.kts")
        settings.writeText(settings.readText().replace("cell(Platform.ARCLIGHT_FABRIC, Integration.NONE)", "").replace("cell(Platform.ARCLIGHT_FABRIC, Integration.VAULT)", ""))
        val output = build.runAgain("help", "-Didea.sync.active=true").output

        assertEquals(setOf("Mine.xml", SERVER_XML, CLIENT_XML, changed.name), configs.list()?.toSet(), "the unchanged runs of the other cells are gone")
        assertTrue("--width 1280" in changed.readText(), "the changed run stays as the author left it")
        assertTrue("Deleted Addon_Server__Arclight_Fabric__None_.xml, the run configuration of a cell that is no longer selected." in output, output)
        assertTrue("Kept ${changed.name}, the run configuration of a cell that is no longer selected, because it changed after the addon plugin wrote it." in output, output)

        build.runAgain("help", "-Didea.sync.active=true")
        assertTrue(changed.isFile, "a later sync keeps the changed run too")
    }

    /**
     * Checks that a sync after a change of `addon.runs.basePort` gives the IntelliJ client runs that Loom writes the new
     * port, and that a client run that the author changed stays as it is, with a message that says to delete it.
     */
    @Test
    fun aNewBasePortReachesTheIdeClients() {
        val build = AddonBuild("ide-client-port")
        build.settingsImports = IMPORTS
        build.settings = """
            |addonRuns {
            |    cell(Platform.FABRIC, Integration.NONE)
            |    cell(Platform.ARCLIGHT_FABRIC, Integration.NONE)
            |}
            """.trimMargin()

        build.run("help", "-Didea.sync.active=true")
        build.runAgain("help", "-Didea.sync.active=true")
        val configs = build.dir.resolve(RUN_CONFIGURATIONS)
        val changed = configs.resolve("Addon_Client__Arclight_Fabric__None_.xml")
        changed.writeText(changed.readText().replace("--quickPlayMultiplayer", "--width 1280 --quickPlayMultiplayer"))
        val properties = build.dir.resolve("gradle.properties")
        properties.writeText(properties.readText() + "addon.runs.basePort=26000\n")

        val output = build.runAgain("help", "-Didea.sync.active=true").output

        assertEquals("--quickPlayMultiplayer 127.0.0.1:26010", option(configs.resolve(CLIENT_XML).readText(), "PROGRAM_PARAMETERS"), "the client joins the new port")
        assertEquals("--width 1280 --quickPlayMultiplayer 127.0.0.1:25630", option(changed.readText(), "PROGRAM_PARAMETERS"), "the changed client stays")
        assertTrue("${changed.name} joins 127.0.0.1:25630, but the server of its cell is on 127.0.0.1:26030. Delete it and sync again, or change its program arguments." in output, output)
    }

    /**
     * Checks that the runs of an addon in a subproject have the project path in their names, those that Loom writes and
     * those that are Gradle tasks, that a server start in the IDE records the active cell, and that a new base port
     * reaches the client run.
     */
    @Test
    fun theRunsOfASubprojectNameTheirProject() {
        val build = AddonBuild("subproject-runs")
        build.settingsImports = IMPORTS
        build.settings = """
            |addonRuns {
            |    cell(Platform.FABRIC, Integration.NONE)
            |    cell(Platform.ARCLIGHT_FABRIC, Integration.NONE)
            |}
            |include("sub")
            """.trimMargin()
        build.addonPluginRequest = "id(\"de.waterdu.atlantis.addon\") apply false"
        build.files["sub/build.gradle.kts"] = "plugins {\n    id(\"de.waterdu.atlantis.addon\")\n}\n"
        build.files["sub/$ADDON_JSON"] = ADDON_METADATA

        build.run("help", "-Didea.sync.active=true")
        build.runAgain("help", "-Didea.sync.active=true")

        val configs = build.dir.resolve(RUN_CONFIGURATIONS)
        val server = configs.resolve("Addon_Server__Fabric__None____sub__sub.xml")
        val client = configs.resolve("Addon_Client__Fabric__None____sub__sub.xml")
        val arclight = configs.resolve("Addon_Server__Arclight_Fabric__None____sub_.xml")
        assertEquals(setOf(server.name, client.name, arclight.name, "Addon_Client__Arclight_Fabric__None____sub__sub.xml"), configs.list()?.toSet())
        assertTrue("name=\"Addon Server (Fabric, None) (:sub)\"" in server.readText(), server.readText())
        assertTrue("name=\"Addon Server (Arclight Fabric, None) (:sub)\"" in arclight.readText(), arclight.readText())
        assertTrue(":sub:prepareAddonRunFabricNone :sub:recordActiveRunFabricNone" in server.readText(), server.readText())

        val properties = build.dir.resolve("gradle.properties")
        properties.writeText(properties.readText() + "addon.runs.basePort=26000\n")
        build.runAgain("help", "-Didea.sync.active=true")
        assertEquals("--quickPlayMultiplayer 127.0.0.1:26010", option(client.readText(), "PROGRAM_PARAMETERS"))
    }

    /**
     * Checks that `addon.runs.basePort` moves the ports of the server and of the client's quick play, and that an empty
     * `addon.runs.serverIp` makes the server bind all addresses while the client joins the loopback address.
     */
    @Test
    fun theGradlePropertiesMoveThePortsAndTheAddress() {
        val build = AddonBuild("run-network")
        build.properties = "addon.runs.basePort=26000\naddon.runs.serverIp="

        build.run("prepareAddonRunFabricNone", "-Didea.sync.active=true")

        val properties = build.dir.resolve("run/fabric-none/server/server.properties").readLines()
        assertTrue("server-port=26010" in properties, "$properties")
        assertTrue("rcon.port=26011" in properties, "$properties")
        assertTrue("server-ip=" in properties, "an empty address binds all addresses: $properties")
        assertEquals("--quickPlayMultiplayer 127.0.0.1:26010", option(build.dir.resolve(RUN_CONFIGURATIONS).resolve(CLIENT_XML).readText(), "PROGRAM_PARAMETERS"))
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
     * Makes an addon build with a client part: `"client": "optional"` and one client class.
     *
     * @param name the name of the folder of the build
     * @return the build
     */
    private fun clientAddon(name: String): AddonBuild = AddonBuild(name).apply {
        files[ADDON_JSON] = """{"id": "functional", "version": "1.0.0", "client": "optional"}"""
        files["src/main/java/example/Example.java"] = "package example;\n\npublic final class Example {\n}\n"
        files["src/client/java/example/ExampleClient.java"] = "package example;\n\npublic final class ExampleClient {\n}\n"
    }

    /**
     * Reads the class path that a probe line prints for a source set.
     *
     * @param output the output of the build
     * @param sourceSet the name of the source set
     * @return the paths of the class path, with `/` as the separator
     */
    private fun classPath(output: String, sourceSet: String): List<String> {
        val line = output.lines().firstOrNull { it.startsWith("PROBE-CLASSPATH $sourceSet\t") } ?: throw AssertionError("No class path of $sourceSet: $output")
        return line.substringAfter('\t').split('|').filter(String::isNotEmpty)
    }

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
        const val SERVER_XML = "Addon_Server__Fabric__None_.xml"
        const val CLIENT_XML = "Addon_Client__Fabric__None_.xml"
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
