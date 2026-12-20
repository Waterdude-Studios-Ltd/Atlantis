package de.waterdu.atlantis.addon.gradle.runs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile

/**
 * Tests the server runs of the Arclight cells in real addon builds: the install of Arclight, Atlantis and the plugins,
 * how the server loads the addon and the agent, the client run of each Arclight cell, the IntelliJ run configurations,
 * and that a build of the addon sets up no Arclight run.
 */
class ArclightRunsTest {

    /**
     * Checks that the prepare task of Arclight NeoForge × Vault downloads Arclight into the download cache, seeds its
     * NeoForge installer, installs the universal Atlantis jar into `mods` and Vault and EssentialsX into `plugins`, and
     * that the server run starts Arclight's launcher from the cache in the cell's server folder. The server loads the
     * addon as the dev addon from its output folders, with Atlantis' agent from `mods` and Trident's hotswap
     * properties, and it builds the addon's classes, not its jar. It prepares and records its cell first. With hotswap
     * off, the server gets no agent, and with `jbr`, it allows enhanced class redefinition.
     */
    @Test
    fun arclightNeoForgeVaultInstallsArclightAtlantisAndPlugins() {
        val build = arclightBuild("arclight-neoforge-vault", "cell(Platform.ARCLIGHT_NEOFORGE, Integration.VAULT)")

        val output = build.run(PREPARE_NEOFORGE_VAULT).output

        val arclight = AddonBuild.DOWNLOAD_CACHE.resolve(NEOFORGE_ARCLIGHT)
        assertTrue(arclight.isFile, "the prepare downloads Arclight into the cache: $output")
        val server = build.dir.resolve("run/arclight-neoforge-vault/server")
        assertEquals(setOf(UNIVERSAL), server.resolve("mods").list()?.toSet(), "the server gets the universal Atlantis jar")
        assertEquals(setOf("Vault-1.7.3.jar", "EssentialsX-2.21.2.jar"), server.resolve("plugins").list()?.toSet(), "the server gets Vault and EssentialsX")
        val installer = installerJson(arclight)
        val seeded = server.resolve("neoforge-${installer.getValue("neoforge")}-installer.jar")
        assertTrue(seeded.isFile, "the prepare seeds the NeoForge installer of Arclight: ${server.list()?.toList()}")
        assertEquals(installer.getValue("neoforgeHash"), sha1(seeded))
        assertTrue("server-port=25626" in server.resolve("server.properties").readLines())
        assertTrue("onboardAccessibility:false" in build.dir.resolve("run/neoforge-none/client/options.txt").readLines(), "the client of a Vault cell is the client with no integration")

        val dir = build.dir.canonicalPath
        val probe = probe(output, SERVER_NEOFORGE_VAULT)
        assertEquals("io.izzel.arclight.server.Launcher", probe["main"])
        assertEquals(arclight.canonicalPath, File(probe.getValue("cp")).canonicalPath, "the server runs the Arclight jar of the cache")
        assertEquals("run/arclight-neoforge-vault/server", probe["dir"])
        assertEquals("nogui", probe["args"])
        val jvm = probe.getValue("jvm").split('|')
        assertTrue("-Datlantis.trident.dev=$dir/build/classes/java/main${File.pathSeparator}$dir/build/resources/main" in jvm, "the dev addon comes from the output folders: $jvm")
        assertTrue("-javaagent:$dir/run/arclight-neoforge-vault/server/mods/$UNIVERSAL" in jvm, "the agent is the universal jar in mods: $jvm")
        assertTrue("-Datlantis.trident.hotswap.enabled=true" in jvm, "$jvm")
        assertTrue("-Datlantis.trident.watch=true" in jvm, "$jvm")

        val dryRun = build.runAgain(SERVER_NEOFORGE_VAULT, "--dry-run").output
        assertTrue(":$PREPARE_NEOFORGE_VAULT SKIPPED" in dryRun, "the server prepares its cell first: $dryRun")
        assertTrue(":recordActiveRunArclightNeoforgeVault SKIPPED" in dryRun, "the server records its cell first: $dryRun")
        assertTrue(Regex("^:compileJava SKIPPED", RegexOption.MULTILINE) in dryRun && Regex("^:processResources SKIPPED", RegexOption.MULTILINE) in dryRun, "the server builds the addon's classes: $dryRun")
        assertFalse(Regex("^:jar SKIPPED", RegexOption.MULTILINE) in dryRun, "the server does not build the addon's jar: $dryRun")

        build.build = "addon { hotswap { enabled = false } }"
        val off = probe(build.run("help").output, SERVER_NEOFORGE_VAULT)
        assertFalse("javaagent" in off.getValue("jvm"), "without hotswap the server loads no agent: $off")
        assertFalse("hotswap" in off.getValue("jvm"), "without hotswap the server turns no hotswap on: $off")
        assertTrue("-Datlantis.trident.dev=" in off.getValue("jvm"), "without hotswap the server still loads the addon: $off")

        build.build = "addon { hotswap { jbr = true } }"
        val jbr = probe(build.run("help").output, SERVER_NEOFORGE_VAULT).getValue("jvm").split('|')
        assertTrue("-XX:+AllowEnhancedClassRedefinition" in jbr, "with jbr the server allows enhanced class redefinition: $jbr")
    }

    /**
     * Checks that the prepare task of Arclight Fabric × None downloads Arclight, seeds its Fabric Loader and installs
     * the universal Atlantis jar and Fabric API, and that the server loads the addon as its jar, which Atlantis remaps
     * to intermediary: the server run and `addonReload` build the jar first. The server run records its cell, and its
     * task works with the configuration cache. Arclight Fabric × None and × Vault get Fabric dev clients that use the
     * client folder of Fabric × None, join the port of their own cell and prepare that cell first.
     */
    @Test
    fun arclightFabricInstallsTheAddonJar() {
        val build = arclightBuild(
            "arclight-fabric",
            "cell(Platform.ARCLIGHT_FABRIC, Integration.NONE)",
            "cell(Platform.ARCLIGHT_FABRIC, Integration.VAULT)"
        )

        val output = build.run(PREPARE_FABRIC_NONE).output

        val arclight = AddonBuild.DOWNLOAD_CACHE.resolve(FABRIC_ARCLIGHT)
        assertTrue(arclight.isFile, "the prepare downloads Arclight into the cache: $output")
        val server = build.dir.resolve("run/arclight-fabric-none/server")
        assertEquals(setOf(UNIVERSAL, "fabric-api-0.116.17+1.21.1.jar"), server.resolve("mods").list()?.toSet())
        val loader = installerJson(arclight).getValue("fabricLoader")
        val seeded = server.resolve("libraries/net/fabricmc/fabric-loader/$loader/fabric-loader-$loader.jar")
        assertTrue(seeded.isFile, "the prepare seeds the Fabric Loader of Arclight")
        assertEquals(installerJson(arclight).getValue("fabricLoaderHash"), sha1(seeded))

        val dir = build.dir.canonicalPath
        val probe = probe(output, SERVER_FABRIC_NONE)
        assertEquals(arclight.canonicalPath, File(probe.getValue("cp")).canonicalPath)
        assertEquals("run/arclight-fabric-none/server", probe["dir"])
        val jvm = probe.getValue("jvm").split('|')
        assertTrue("-Datlantis.trident.dev=$dir/build/libs/functional-addon.jar" in jvm, "the server loads the addon as its jar: $jvm")
        assertTrue("-javaagent:$dir/run/arclight-fabric-none/server/mods/$UNIVERSAL" in jvm, "$jvm")

        val dryRun = build.runAgain(SERVER_FABRIC_NONE, "--dry-run", "--configuration-cache").output
        assertTrue(Regex("^:jar SKIPPED", RegexOption.MULTILINE) in dryRun, "the server builds the addon's jar first: $dryRun")
        assertTrue(":$PREPARE_FABRIC_NONE SKIPPED" in dryRun && ":recordActiveRunArclightFabricNone SKIPPED" in dryRun, dryRun)
        val reused = build.runAgain(SERVER_FABRIC_NONE, "--dry-run", "--configuration-cache").output
        assertTrue("Configuration cache entry reused." in reused, "the server task works with the configuration cache: $reused")

        val reload = build.runAgain("addonReload", "--dry-run").output
        assertTrue(Regex("^:jar SKIPPED", RegexOption.MULTILINE) in reload, "addonReload builds the jar first: $reload")

        mapOf(CLIENT_FABRIC_NONE to PREPARE_FABRIC_NONE, CLIENT_FABRIC_VAULT to "prepareAddonRunArclightFabricVault").forEach { (client, prepare) ->
            val clientRun = build.runAgain(client, "--dry-run").output
            assertTrue(":$prepare SKIPPED" in clientRun, "$client prepares its own cell: $clientRun")
            assertFalse(":prepareAddonRunFabricNone SKIPPED" in clientRun, "$client does not prepare Fabric × None: $clientRun")
            assertFalse(Regex("^:recordActiveRun\\S* SKIPPED", RegexOption.MULTILINE) in clientRun, "$client records no active run: $clientRun")
        }
    }

    /**
     * Checks that IntelliJ gets a Gradle run configuration for the server of each Arclight cell, which starts its task,
     * and a client run that joins each Arclight server: the Fabric dev clients of Arclight Fabric × None and × Vault
     * prepare their cell before launch and join their cell's port. Every Arclight cell has a client task.
     */
    @Test
    fun arclightCellsHaveIdeRuns() {
        val build = arclightBuild(
            "arclight-ide",
            "cell(Platform.ARCLIGHT_NEOFORGE, Integration.NONE)",
            "cell(Platform.ARCLIGHT_NEOFORGE, Integration.PIXELMON)",
            "cell(Platform.ARCLIGHT_NEOFORGE, Integration.COBBLEMON)",
            "cell(Platform.ARCLIGHT_NEOFORGE, Integration.VAULT)",
            "cell(Platform.ARCLIGHT_FABRIC, Integration.NONE)",
            "cell(Platform.ARCLIGHT_FABRIC, Integration.COBBLEMON)",
            "cell(Platform.ARCLIGHT_FABRIC, Integration.VAULT)"
        )

        build.run("ideaSyncTask")

        val configs = build.dir.resolve(RUN_CONFIGURATIONS)
        val arclightCells = Cell.valid().filter { it.platform.isArclight }
        assertEquals(7, arclightCells.size)
        for (cell in arclightCells) {
            val name = "addon Server (${cell.displayName})"
            val file = configs.resolve(name.replace(Regex("[^a-zA-Z0-9\$_]"), "_") + ".xml")
            assertTrue(file.isFile, "IntelliJ gets the run $name: ${configs.list()?.toList()}")
            val xml = file.readText()
            assertTrue("name=\"$name\" type=\"GradleRunConfiguration\"" in xml, xml)
            assertTrue("<option value=\":runAddonServer${cell.taskSuffix}\" />" in xml, "the run starts the server task, which records its cell: $xml")
            assertTrue(build.dir.resolve("run/${cell.id}/server").isDirectory, "the sync makes the server folder of ${cell.id}")
        }

        mapOf("None" to 25630, "Vault" to 25636).forEach { (integration, port) ->
            val xml = configs.resolve("addon_Client__Arclight_Fabric__${integration}_.xml").readText()
            assertTrue("type=\"Application\"" in xml, xml)
            assertTrue("--quickPlayMultiplayer 127.0.0.1:$port" in xml, "the client joins the port of its Arclight cell: $xml")
            assertTrue("\$PROJECT_DIR\$/run/fabric-none/client/" in xml, "the client uses the client folder of Fabric × None: $xml")
            val before = Regex("<option[^>]*name=\"Gradle.BeforeRunTask\"[^>]*>").find(xml)?.value.orEmpty()
            assertTrue("tasks=\":prepareAddonRunArclightFabric$integration\"" in before, "the IDE client prepares its cell before launch: $xml")
        }
        assertTrue(configs.resolve("addon_Client__Arclight_Fabric__Cobblemon_.xml").isFile)

        val clients = arclightCells.map { cell -> if (cell.platform.loader == Platform.NEOFORGE) ":addon-runs-neoforge:runAddonClient${cell.taskSuffix}" else ":runAddonClient${cell.taskSuffix}" }
        val dryRun = build.runAgain(*(clients + "--dry-run").toTypedArray()).output
        clients.forEach { assertTrue("$it SKIPPED" in dryRun, "every Arclight cell has a client run: $it") }
    }

    /**
     * Checks that `jar`, `assemble`, `build`, `check`, `test` and `clean` run no prepare, record or run task of the
     * Arclight cells, so a build of the addon downloads nothing for the runs, and that a real `build` writes no game
     * folder.
     */
    @Test
    fun aBuildSetsUpNoArclightRun() {
        val build = arclightBuild(
            "arclight-build",
            "cell(Platform.ARCLIGHT_NEOFORGE, Integration.VAULT)",
            "cell(Platform.ARCLIGHT_FABRIC, Integration.NONE)"
        )
        build.run("help")

        listOf("jar", "assemble", "build", "check", "test", "clean").forEach { task ->
            val output = build.runAgain(task, "--dry-run").output
            assertFalse(Regex("^:(prepareAddonRun|recordActiveRun|runAddon)\\S* SKIPPED$", RegexOption.MULTILINE) in output, "$task sets up no run: $output")
        }

        build.runAgain("build")
        assertFalse(build.dir.resolve("run").exists(), "a build writes no game folder")
    }

    /**
     * Makes an addon build that selects cells and prints the settings of the Arclight server tasks.
     *
     * @param name the name of the folder of the build
     * @param cells the lines in `addonRuns { }`
     * @return the build
     */
    private fun arclightBuild(name: String, vararg cells: String): AddonBuild = AddonBuild(name).apply {
        settingsImports = IMPORTS
        settings = """
            |addonRuns {
            |    ${cells.joinToString("\n    ")}
            |}
            |
            |$PROBE
            """.trimMargin()
        files["src/main/resources/addon.json"] = """{"id": "functional", "version": "1.0.0"}"""
    }

    /**
     * Reads the probe line of an Arclight server task.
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
     * Reads the installer section of `META-INF/installer.json` in an Arclight jar.
     *
     * @param arclight the Arclight jar
     * @return the string values of the section, by key
     */
    private fun installerJson(arclight: File): Map<String, String> {
        val text = ZipFile(arclight).use { zip -> zip.getInputStream(zip.getEntry("META-INF/installer.json")).use { it.readBytes().decodeToString() } }
        val section = text.substringAfter("\"installer\"")
        return Regex("\"(\\w+)\"\\s*:\\s*\"([^\"]*)\"").findAll(section).associate { it.groupValues[1] to it.groupValues[2] }
    }

    /**
     * Gives the SHA-1 of a file.
     *
     * @param file the file
     * @return the SHA-1, as lowercase hexadecimal digits
     */
    private fun sha1(file: File): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(file.readBytes()))

    private companion object {
        const val RUN_CONFIGURATIONS = ".idea/runConfigurations"
        const val UNIVERSAL = "atlantis-10.0.0+1.21.1.jar"
        const val NEOFORGE_ARCLIGHT = "arclight-neoforge-1.21.1-1.0.1-8ec9529.jar"
        const val FABRIC_ARCLIGHT = "arclight-fabric-1.21.1-1.0.1-8ec9529.jar"
        const val PREPARE_NEOFORGE_VAULT = "prepareAddonRunArclightNeoforgeVault"
        const val SERVER_NEOFORGE_VAULT = "runAddonServerArclightNeoforgeVault"
        const val PREPARE_FABRIC_NONE = "prepareAddonRunArclightFabricNone"
        const val SERVER_FABRIC_NONE = "runAddonServerArclightFabricNone"
        const val CLIENT_FABRIC_NONE = "runAddonClientArclightFabricNone"
        const val CLIENT_FABRIC_VAULT = "runAddonClientArclightFabricVault"
        const val IMPORTS = """
            import de.waterdu.atlantis.addon.gradle.runs.Integration
            import de.waterdu.atlantis.addon.gradle.runs.Platform
        """

        val PROBE = """
            |gradle.projectsEvaluated {
            |    rootProject.tasks.withType(JavaExec::class.java).matching { it.name.startsWith("runAddonServerArclight") }.forEach { task ->
            |        println("PROBE " + task.name + "\tmain=" + task.mainClass.get() + "\tcp=" + task.classpath.files.joinToString("|") + "\tdir=" + task.workingDir.relativeTo(rootDir).path + "\targs=" + task.args.orEmpty().joinToString("|") + "\tjvm=" + task.allJvmArgs.joinToString("|"))
            |    }
            |}
            |""".trimMargin()
    }
}
