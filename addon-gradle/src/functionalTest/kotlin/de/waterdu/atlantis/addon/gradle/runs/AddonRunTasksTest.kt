package de.waterdu.atlantis.addon.gradle.runs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Tests the tasks that talk to the server of a cell, `addonStop` and `addonReload`, in real addon builds with two
 * cells and fake RCON servers.
 */
class AddonRunTasksTest {

    /**
     * Checks that `addonStop` stops the server of the active cell and no other, that `--cell` names another cell, that
     * a reused configuration cache still reads the active cell when the task runs, and that the task passes when the
     * server of the active cell does not run. The first run does not use the configuration cache, because Loom writes
     * the Minecraft jars of a new Loom cache while it configures, and that makes the next run calculate the task graph
     * again.
     */
    @Test
    fun addonStopReachesTheActiveCell() {
        FakeRcon().use { fabric ->
            FakeRcon().use { arclight ->
                val build = twoCells("stop")
                build.files[FABRIC_PROPERTIES] = fabric.serverProperties()
                build.files[ARCLIGHT_PROPERTIES] = arclight.serverProperties()
                build.files[ACTIVE_RUN] = "$ARCLIGHT\n"

                build.run("help")
                build.runAgain("addonStop", "--configuration-cache")
                assertEquals(listOf("stop"), arclight.commands, "the active cell stops")
                assertEquals(emptyList<String>(), fabric.commands, "the other cell keeps running")

                build.dir.resolve(ACTIVE_RUN).writeText("$FABRIC\n")
                val reused = build.runAgain("addonStop", "--configuration-cache").output
                assertTrue("Configuration cache entry reused." in reused, "the second run reuses the configuration cache")
                assertEquals(listOf("stop"), fabric.commands, "the reused task reads the active cell when it runs")
                assertEquals(listOf("stop"), arclight.commands)
            }
        }

        val build = twoCells("stop-named")
        FakeRcon().use { fabric ->
            build.files[FABRIC_PROPERTIES] = fabric.serverProperties()
            build.files[ACTIVE_RUN] = "$ARCLIGHT\n"
            build.run("addonStop", "--cell", FABRIC)
            assertEquals(listOf("stop"), fabric.commands, "--cell names the cell to stop")
        }

        val output = build.runAgain("addonStop").output
        assertTrue("Nothing to stop: the server of the cell Arclight Fabric, None does not answer over RCON, so it is not running, or its RCON is off." in output, "a stop without a server passes: $output")
    }

    /**
     * Checks that `addonStop --all` stops the server of each cell whose RCON answers, also of a cell that is no longer
     * selected, skips a cell whose server does not run, passes when no server runs, and refuses `--cell` with it.
     */
    @Test
    fun addonStopAllStopsEachRunningServer() {
        FakeRcon().use { fabric ->
            FakeRcon().use { arclight ->
                FakeRcon().use { deselected ->
                    val build = twoCells("stop-all")
                    build.files[FABRIC_PROPERTIES] = fabric.serverProperties()
                    build.files[ARCLIGHT_PROPERTIES] = arclight.serverProperties()
                    build.files["run/fabric-cobblemon/server/server.properties"] = deselected.serverProperties()
                    build.files["run/neoforge-none/server/server.properties"] = "enable-rcon=true\nrcon.port=${closedPort()}\nrcon.password=functional\n"
                    build.files[ACTIVE_RUN] = "$FABRIC\n"

                    val output = build.run("addonStop", "--all").output

                    listOf(fabric, arclight, deselected).forEach { assertEquals(listOf("stop"), it.commands, "each running server stops") }
                    listOf("Fabric, None", "Arclight Fabric, None", "Fabric, Cobblemon").forEach { cell ->
                        assertTrue("Stopped the server of the cell $cell." in output, output)
                    }
                    assertFalse("NeoForge, None" in output, "a server that does not run is skipped: $output")

                    val none = build.runAgain("addonStop", "--all").output
                    assertTrue("Nothing to stop: no server of the addon is running." in none, none)
                    val both = build.fail("addonStop", "--all", "--cell", FABRIC).output
                    assertTrue("Use --cell or --all, not both." in both, both)
                }
            }
        }
    }

    /**
     * Checks that `addonStop --all` stops and awaits the servers of the addon although the server of another project,
     * which refuses the password, has the port of an earlier cell, and that it then fails and names that cell.
     */
    @Test
    fun addonStopAllGoesOnAfterARefusedLogin() {
        FakeRcon().use { fabric ->
            FakeRcon(refuseLogin = true).use { other ->
                FakeRcon().use { arclight ->
                    val build = twoCells("stop-all-refused")
                    build.files["run/neoforge-none/server/server.properties"] = fabric.serverProperties()
                    build.files[FABRIC_PROPERTIES] = other.serverProperties()
                    build.files[ARCLIGHT_PROPERTIES] = arclight.serverProperties()

                    val output = build.fail("addonStop", "--all").output

                    listOf(fabric, arclight).forEach { assertEquals(listOf("stop"), it.commands, "each server of the addon stops") }
                    assertEquals(emptyList<String>(), other.commands)
                    listOf("NeoForge, None", "Arclight Fabric, None").forEach { cell ->
                        assertTrue("Stopped the server of the cell $cell." in output, output)
                    }
                    assertTrue("Could not log in over RCON to the server of the cell Fabric, None" in output, output)
                }
            }
        }
    }

    /**
     * Checks that `addonReload` waits for a server that answers after more than the 10 seconds of the login timeout, to
     * the reload command and to the request for the result.
     */
    @Test
    fun addonReloadWaitsForABusyServer() {
        val busy = FakeRcon { command ->
            Thread.sleep(11_000)
            when (command) {
                "atlantis trident reload functional" -> "Started the reload of functional as change #7."
                "atlantis trident result 7" -> "Change #7 (reload) finished. Reloaded addon functional."
                else -> "Unknown command."
            }
        }
        busy.use {
            val build = twoCells("reload-busy")
            build.files["src/main/resources/addon.json"] = """{"id": "functional", "version": "1.0.0"}"""
            build.files[FABRIC_PROPERTIES] = busy.serverProperties()

            val output = build.run("addonReload", "--cell", FABRIC).output

            assertTrue("Change #7 (reload) finished." in output, output)
            assertEquals(1, Regex("Still waiting for the server of the cell Fabric, None").findAll(output).count(), output)
        }
    }

    /**
     * Checks what `addonReload` says when it gives up: nothing was sent if the login gets no answer, the change can still
     * complete if the command gets none, and the change still runs if the server says so until the end.
     */
    @Test
    fun addonReloadSaysWhatATimeoutMeans() {
        val build = twoCells("reload-timeout")
        build.build += "\ntasks.named<de.waterdu.atlantis.addon.gradle.AddonReload>(\"addonReload\") { timeoutSeconds.set(2) }\n"
        build.files["src/main/resources/addon.json"] = """{"id": "functional", "version": "1.0.0"}"""
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { silent ->
            build.files[FABRIC_PROPERTIES] = "enable-rcon=true\nrcon.port=${silent.localPort}\nrcon.password=functional\n"

            val output = build.fail("addonReload", "--cell", FABRIC).output

            assertTrue("Nothing was sent" in output, output)
            assertFalse("can still complete" in output, output)
        }

        FakeRcon { Thread.sleep(5_000).let { "" } }.use { hung ->
            build.files[FABRIC_PROPERTIES] = hung.serverProperties()

            val output = build.fail("addonReload", "--cell", FABRIC).output

            assertTrue("can still complete" in output, output)
        }

        FakeRcon { command -> if ("result" in command) "Change #7 is still running." else "Started the reload of functional as change #7." }.use { slow ->
            build.files[FABRIC_PROPERTIES] = slow.serverProperties()

            val output = build.fail("addonReload", "--cell", FABRIC).output

            assertTrue("Change #7 is still running after 2 seconds" in output, output)
        }
    }

    /**
     * Checks that `addonReload` and `addonStop` no longer reach the server run of the plugin before cells: with two
     * selected cells and none active, both fail and name `--cell` and the cells, even if `run/server` has RCON set up.
     * The old `prepareAddonRun` task is gone too.
     */
    @Test
    fun theRunBeforeCellsIsNoLongerATarget() {
        FakeRcon().use { legacy ->
            val build = twoCells("no-legacy")
            build.files["src/main/resources/addon.json"] = """{"id": "functional", "version": "1.0.0"}"""
            build.files["run/server/server.properties"] = legacy.serverProperties()

            val reload = build.fail("addonReload").output
            val stop = build.fail("addonStop").output
            val tasks = build.run("tasks", "--all").output

            assertTrue(NO_ACTIVE_CELL in reload, reload)
            assertTrue(NO_ACTIVE_CELL in stop, stop)
            assertEquals(emptyList<String>(), legacy.commands, "the run before cells gets nothing")
            assertFalse("\nprepareAddonRun - " in tasks, "the old prepare task is gone")
        }
    }

    /**
     * Checks that `addonReload` reloads the addon on the server of the named cell, not the active one, and that it
     * fails for a cell that is not selected.
     */
    @Test
    fun addonReloadTakesACell() {
        val reload = FakeRcon { command ->
            when (command) {
                "atlantis trident reload functional" -> "Started the reload of functional as change #7."
                "atlantis trident result 7" -> "Change #7 (reload) finished. Reloaded addon functional."
                else -> "Unknown command."
            }
        }
        reload.use {
            FakeRcon().use { active ->
                val build = twoCells("reload")
                build.files["src/main/resources/addon.json"] = """{"id": "functional", "version": "1.0.0"}"""
                build.files[FABRIC_PROPERTIES] = active.serverProperties()
                build.files[ARCLIGHT_PROPERTIES] = reload.serverProperties()
                build.files[ACTIVE_RUN] = "$FABRIC\n"

                val output = build.run("addonReload", "--cell", ARCLIGHT).output

                assertEquals(listOf("atlantis trident reload functional", "atlantis trident result 7"), reload.commands)
                assertEquals(emptyList<String>(), active.commands, "the active cell gets nothing")
                assertTrue(":jar" in output, "an Arclight Fabric cell loads the addon as its jar, so the reload builds it")
                assertTrue("Change #7 (reload) finished." in output)

                val unknown = build.fail("addonReload", "--cell", "neoforge-none").output
                assertTrue("The cell neoforge-none is not selected. The selected cells are fabric-none, arclight-fabric-none." in unknown, unknown)
            }
        }
    }

    /**
     * Checks that the prepare task of a cell installs the cell's mods from their repositories, with a reused
     * configuration cache too, that an extra mod already on the addon's run class path does not reach the Fabric dev
     * run, and that the addon's dependencies reach Trident's folder of the server and of the client. The two prepares
     * share a client folder and run one after the other in matrix order, whatever the order on the command line. A
     * prepare does not record the active run. The extra mod that the Arclight cell installs itself gives one warning
     * with the Gradle property of its version.
     */
    @Test
    fun prepareInstallsTheModsOfTheCell() {
        val build = twoCells("prepare")
        build.settings += """
            |
            |addonRuns {
            |    extraMods({ it.platform.loader == Platform.FABRIC }, "net.fabricmc.fabric-api:fabric-api:0.116.17+1.21.1")
            |}
            """.trimMargin()
        build.build = """
            |dependencies {
            |    addonRuntime(files("libs/other-addon-1.0.0.jar"))
            |}
            """.trimMargin()
        build.files["libs/other-addon-1.0.0.jar"] = "an addon"

        val help = build.run("help").output
        val pin = "The cell Arclight Fabric, None does not install the extra mod net.fabricmc.fabric-api:fabric-api:0.116.17+1.21.1, because it installs net.fabricmc.fabric-api:fabric-api itself. Set the Gradle property addon.fabricApi to change its version."
        assertEquals(1, help.split(pin).size - 1, "one warning names the property of the module that the cell installs: $help")
        assertFalse("The cell Fabric, None does not install" in help, "the Fabric dev run has Fabric API on its class path, which is no pin: $help")
        build.runAgain("prepareAddonRunArclightFabricNone", "prepareAddonRunFabricNone", "--configuration-cache", "--parallel")
        build.dir.resolve("run").deleteRecursively()
        val reused = build.runAgain("prepareAddonRunArclightFabricNone", "prepareAddonRunFabricNone", "--configuration-cache", "--parallel").output

        assertTrue("Configuration cache entry reused." in reused, "the second run reuses the configuration cache")
        val arclight = build.dir.resolve("run/$ARCLIGHT/server")
        assertEquals(setOf("atlantis-10.0.0+1.21.1.jar", "fabric-api-0.116.17+1.21.1.jar"), arclight.resolve("mods").list()?.toSet())
        assertTrue(arclight.resolve("config/atlantis/trident/other-addon-1.0.0.jar").isFile)
        assertTrue("server-port=25630" in arclight.resolve("server.properties").readLines())
        assertEquals(emptyList<String>(), build.dir.resolve("run/$FABRIC/server/mods").list()?.toList().orEmpty(), "Fabric API is on the class path of the Fabric dev run")
        assertEquals(emptyList<String>(), build.dir.resolve("run/$FABRIC/client/mods").list()?.toList().orEmpty())
        assertTrue("onboardAccessibility:false" in build.dir.resolve("run/$FABRIC/client/options.txt").readLines())
        assertTrue(reused.indexOf(":prepareAddonRunFabricNone") in 0 until reused.indexOf(":prepareAddonRunArclightFabricNone"), "the prepares run in matrix order: $reused")
        assertFalse(build.dir.resolve(ACTIVE_RUN).exists(), "a prepare does not record the active run")
        assertTrue(build.dir.resolve("run/$FABRIC/server/config/atlantis/trident/other-addon-1.0.0.jar").isFile, "every server gets the addon's dependencies")
        assertTrue(build.dir.resolve("run/$FABRIC/client/config/atlantis/trident/other-addon-1.0.0.jar").isFile, "every client gets the addon's dependencies")
    }

    /**
     * Checks that only the start of a server run changes the active cell: building the run source set and preparing a
     * cell keep it, the client run does not record its cell, and the server run records its cell before it starts.
     */
    @Test
    fun onlyAServerRunChangesTheActiveCell() {
        val build = twoCells("active-run")
        build.files["src/main/resources/addon.json"] = """{"id": "functional", "version": "1.0.0"}"""
        build.files[ACTIVE_RUN] = "$ARCLIGHT\n"

        build.run("addonRunClasses", "prepareAddonRunFabricNone")
        assertEquals(ARCLIGHT, build.dir.resolve(ACTIVE_RUN).readText().trim(), "a build of the run source set and a prepare keep the active cell")

        val client = build.runAgain("runAddonClientFabricNone", "--dry-run").output
        assertFalse(":recordActiveRun" in client, "the client run records no cell: $client")
        val server = build.runAgain("runAddonServerFabricNone", "--dry-run").output
        assertTrue(":recordActiveRunFabricNone SKIPPED" in server, "the server run records its cell first: $server")

        build.runAgain("recordActiveRunFabricNone")
        assertEquals(FABRIC, build.dir.resolve(ACTIVE_RUN).readText().trim(), "the record task of the server run sets the active cell")
    }

    /**
     * Gives a port of the loopback address that nothing listens on.
     *
     * @return the port
     */
    private fun closedPort(): Int = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

    /**
     * Gives an addon build that selects Fabric and Arclight Fabric with no integration.
     *
     * @param name the name of the folder of the build
     * @return the build
     */
    private fun twoCells(name: String): AddonBuild = AddonBuild(name).apply {
        settingsImports = IMPORTS
        settings = """
            |addonRuns {
            |    cell(Platform.FABRIC, Integration.NONE)
            |    cell(Platform.ARCLIGHT_FABRIC, Integration.NONE)
            |}
            """.trimMargin()
    }

    private companion object {

        /**
         * The ID of the first cell of the builds.
         */
        const val FABRIC = "fabric-none"

        /**
         * The ID of the second cell of the builds.
         */
        const val ARCLIGHT = "arclight-fabric-none"

        /**
         * The `server.properties` of the first cell, by its path in the build.
         */
        const val FABRIC_PROPERTIES = "run/$FABRIC/server/server.properties"

        /**
         * The `server.properties` of the second cell, by its path in the build.
         */
        const val ARCLIGHT_PROPERTIES = "run/$ARCLIGHT/server/server.properties"

        /**
         * The file that names the active cell, by its path in the build.
         */
        const val ACTIVE_RUN = "build/addon/active-run"

        /**
         * The error of a task that finds several cells and no active one.
         */
        const val NO_ACTIVE_CELL = "No cell is active, and several are selected. Name one with --cell: fabric-none, arclight-fabric-none."

        /**
         * The imports of the cell model for `settings.gradle.kts`.
         */
        const val IMPORTS = """
            import de.waterdu.atlantis.addon.gradle.runs.Integration
            import de.waterdu.atlantis.addon.gradle.runs.Platform
        """
    }
}
