package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.remote.Downloads
import groovy.json.JsonSlurper
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Tests the game folders that [PrepareAddonRun] writes.
 */
class PrepareAddonRunTest {

    @TempDir
    lateinit var dir: File

    private val project by lazy { ProjectBuilder.builder().withProjectDir(dir).build() }
    private var prepares = 0

    /**
     * Checks that the server folder gets the EULA, and a `server.properties` with the cell's ports, offline mode, the
     * loopback address and RCON, and that the other lines of the file stay.
     */
    @Test
    fun prepareWritesEulaPropertiesAndRcon() {
        val cell = Cell(Platform.ARCLIGHT_FABRIC, Integration.NONE)
        val server = dir.resolve(RunFolders.server(cell))
        server.mkdirs()
        server.resolve("server.properties").writeText("motd=My server\nserver-port=1\nonline-mode=true\n")

        prepare(cell)

        assertEquals("eula=true\n", server.resolve("eula.txt").readText())
        val properties = server.resolve("server.properties").readLines()
        assertEquals(listOf("motd=My server", "server-port=25630", "online-mode=false"), properties.take(3))
        assertTrue("server-ip=127.0.0.1" in properties)
        assertTrue("enable-rcon=true" in properties)
        assertTrue("rcon.port=25631" in properties)
        assertTrue(properties.single { it.startsWith("rcon.password=") }.matches(Regex("rcon\\.password=[0-9a-f]{32}")))
    }

    /**
     * Checks that the server binds the address of `addon.runs.serverIp`, and all addresses with an empty value.
     */
    @Test
    fun prepareWritesTheServerAddress() {
        val cell = Cell.DEFAULT
        val properties = dir.resolve(RunFolders.server(cell)).resolve("server.properties")

        prepare(cell) {
            serverIp.set("")
        }
        assertTrue("server-ip=" in properties.readLines(), "an empty address binds all addresses")

        prepare(cell) {
            serverIp.set("192.168.0.5")
        }
        assertTrue("server-ip=192.168.0.5" in properties.readLines())
    }

    /**
     * Checks that only the owner can read and write `server.properties`, which holds the RCON password, for a new file
     * and for a file that others could read.
     */
    @Test
    fun onlyTheOwnerReadsTheServerProperties() {
        assumeTrue(dir.toPath().fileSystem.supportedFileAttributeViews().contains("posix"), "the file system has POSIX permissions")
        val cell = Cell.DEFAULT
        val properties = dir.resolve(RunFolders.server(cell)).resolve("server.properties").toPath()

        prepare(cell)
        assertEquals(OWNER_ONLY, Files.getPosixFilePermissions(properties))

        Files.setPosixFilePermissions(properties, PosixFilePermissions.fromString("rw-r--r--"))
        prepare(cell)
        assertEquals(OWNER_ONLY, Files.getPosixFilePermissions(properties))
    }

    /**
     * Checks that a second prepare keeps the RCON password of the first, and keeps a password that the author set.
     */
    @Test
    fun prepareKeepsTheRconPassword() {
        val cell = Cell.DEFAULT
        val properties = dir.resolve(RunFolders.server(cell)).resolve("server.properties")

        prepare(cell)
        val first = password(properties)
        prepare(cell)
        assertEquals(first, password(properties))

        properties.writeText(properties.readText().replace("rcon.password=$first", "rcon.password=secret"))
        prepare(cell)
        assertEquals("secret", password(properties))
    }

    /**
     * Checks that a second prepare removes the mods and plugins that the first one placed and the second does not, and
     * keeps the files that the author put there. A file from outside the download cache, such as a jar of `~/.m2`, is
     * a copy, not a hard link, so a write to its source in place does not reach the game folder.
     */
    @Test
    fun aSecondPrepareRemovesOnlyWhatTheFirstPlaced() {
        val cell = Cell(Platform.ARCLIGHT_NEOFORGE, Integration.VAULT)
        val server = dir.resolve(RunFolders.server(cell))
        val client = dir.resolve(RunFolders.client(cell))
        val kept = jar("kept.jar")
        val dropped = jar("dropped.jar")
        val plugin = jar("Plugin.jar")
        val clientMod = jar("client-mod.jar")

        prepare(cell) {
            serverMods.from(kept, dropped)
            serverPlugins.from(plugin)
            clientMods.from(clientMod)
        }
        assertFalse(Files.isSameFile(kept.toPath(), server.resolve("mods/kept.jar").toPath()), "the mod is a copy")
        if ("unix" in dir.toPath().fileSystem.supportedFileAttributeViews()) {
            assertEquals(1, Files.getAttribute(server.resolve("mods/kept.jar").toPath(), "unix:nlink"), "the copy has one link")
        }

        assertTrue(server.resolve("plugins/Plugin.jar").isFile)
        assertTrue(client.resolve("mods/client-mod.jar").isFile)
        server.resolve("mods/own.jar").writeText("the author's mod")
        server.resolve("plugins/Own.jar").writeText("the author's plugin")
        client.resolve("mods/own-client.jar").writeText("the author's client mod")

        prepare(cell) {
            serverMods.from(kept)
        }

        assertEquals(setOf("kept.jar", "own.jar"), server.resolve("mods").list()?.toSet())
        assertEquals(setOf("Own.jar"), server.resolve("plugins").list()?.toSet())
        assertEquals(setOf("own-client.jar"), client.resolve("mods").list()?.toSet())
        assertEquals("mods/kept.jar", server.resolve(".atlantis-managed").readText())
    }

    /**
     * Checks that the addons that this addon depends on go into Trident's folder of the server and of the client,
     * because the client loads the addon too, and that a later prepare without them removes them from both.
     */
    @Test
    fun addonDependenciesAreInstalled() {
        val cell = Cell(Platform.NEOFORGE, Integration.NONE)
        val dependency = jar("other-addon-1.0.0.jar")
        val trident = dir.resolve(RunFolders.server(cell)).resolve("config/atlantis/trident")
        val clientTrident = dir.resolve(RunFolders.client(cell)).resolve("config/atlantis/trident")

        prepare(cell) {
            addonRuntime.from(dependency)
        }
        assertTrue(trident.resolve(dependency.name).isFile)
        assertTrue(clientTrident.resolve(dependency.name).isFile, "the client gets the addon's dependencies")

        prepare(cell)
        assertFalse(trident.resolve(dependency.name).exists())
        assertFalse(clientTrident.resolve(dependency.name).exists())
    }

    /**
     * Checks that a fresh client folder gets the first-run options, so that no onboarding screen blocks quick play,
     * and that an existing `options.txt` keeps the author's other lines and the author's values of the keys that the
     * prepare sets only when they are missing, such as the narrator. The accessibility screen stays off at each prepare.
     */
    @Test
    fun prepareWritesClientOptionsAndKeepsTheAuthorsOwn() {
        val fresh = Cell(Platform.NEOFORGE, Integration.COBBLEMON)
        prepare(fresh)
        assertEquals(FIRST_RUN_OPTIONS, dir.resolve(RunFolders.client(fresh)).resolve("options.txt").readLines().toSet())

        val cell = Cell.DEFAULT
        val options = dir.resolve(RunFolders.client(cell)).resolve("options.txt")
        options.parentFile.mkdirs()
        options.writeText("version:3955\nnarrator:2\nfov:0.5\nonboardAccessibility:true\n")

        prepare(cell)

        val lines = options.readLines()
        assertEquals(listOf("version:3955", "narrator:2", "fov:0.5", "onboardAccessibility:false"), lines.take(4))
        assertEquals(FIRST_RUN_OPTIONS - "narrator:0" + setOf("version:3955", "narrator:2", "fov:0.5"), lines.toSet())
        assertEquals(lines.size, lines.toSet().size, "no option is written twice")
    }

    /**
     * Checks that a prepare does not change the active run, and that [RecordActiveRun] records its cell.
     */
    @Test
    fun onlyTheRecordTaskChangesTheActiveRun() {
        val activeRun = dir.resolve("build/addon/active-run")
        activeRun.parentFile.mkdirs()
        activeRun.writeText("fabric-cobblemon\n")

        prepare(Cell(Platform.ARCLIGHT_NEOFORGE, Integration.PIXELMON))
        assertEquals("fabric-cobblemon", activeRun.readText().trim(), "a prepare keeps the active run")

        RecordActiveRun.register(project, Cell(Platform.ARCLIGHT_NEOFORGE, Integration.PIXELMON)).get().record()
        assertEquals("arclight-neoforge-pixelmon", activeRun.readText().trim(), "the record task writes its cell")
    }

    /**
     * Checks that a download lands in the cache and then in the folder of its side, as a hard link to the cache.
     */
    @Test
    fun downloadsReachTheirFolder() {
        val cell = Cell(Platform.NEOFORGE, Integration.PIXELMON)
        val source = jar("Pixelmon-source.jar")

        prepare(cell) {
            downloads.add(RunDownload(source.toURI().toString(), "Pixelmon.jar", Side.CLIENT, "mods", IntegrationArtifacts.PIXELMON_JAR_PROPERTY, null))
        }

        assertTrue(dir.resolve("cache/Pixelmon.jar").isFile)
        assertTrue(Files.isSameFile(dir.resolve("cache/Pixelmon.jar").toPath(), dir.resolve(RunFolders.client(cell)).resolve("mods/Pixelmon.jar").toPath()))
        assertFalse(dir.resolve(RunFolders.server(cell)).resolve("mods/Pixelmon.jar").exists())
    }

    /**
     * Checks that a download with a known SHA-256 is refused if it has another one, with both hashes and the property for
     * a local file in the error, and that nothing reaches the game folder.
     */
    @Test
    fun aDownloadWithAnotherHashIsRefused() {
        val cell = Cell(Platform.NEOFORGE, Integration.PIXELMON)
        val source = jar("Pixelmon-source.jar")
        val expected = "0".repeat(64)

        val failure = assertThrows(GradleException::class.java) {
            prepare(cell) {
                downloads.add(RunDownload(source.toURI().toString(), "Pixelmon.jar", Side.SERVER, "mods", IntegrationArtifacts.PIXELMON_JAR_PROPERTY, expected))
            }
        }

        listOf("Pixelmon-source.jar", expected, Downloads.sha256(source), "addon.pixelmon.jar").forEach { assertTrue(it in failure.message.orEmpty(), failure.message) }
        assertFalse(dir.resolve("cache/Pixelmon.jar").exists())
        assertFalse(dir.resolve(RunFolders.server(cell)).resolve("mods/Pixelmon.jar").exists())
    }

    /**
     * Checks that a local file of a Gradle property that does not exist fails the prepare with the name of the
     * property.
     */
    @Test
    fun aMissingOverrideNamesItsProperty() {
        val missing = dir.resolve("libs/Pixelmon.jar")

        val failure = assertThrows(GradleException::class.java) {
            prepare(Cell(Platform.NEOFORGE, Integration.PIXELMON)) {
                overrides.put(IntegrationArtifacts.PIXELMON_JAR_PROPERTY, missing)
                serverMods.from(missing)
            }
        }

        assertEquals("The Gradle property addon.pixelmon.jar names ${missing.path}, which does not exist.", failure.message)
    }

    /**
     * Checks that the local jar of `addon.arclight.jar` seeds the loader of an Arclight cell without a download of the
     * Arclight jar. The installer that the jar names is in the server folder already, so nothing else is downloaded.
     */
    @Test
    fun aLocalArclightJarIsNotDownloaded() {
        val cell = Cell(Platform.ARCLIGHT_NEOFORGE, Integration.NONE)
        val installer = dir.resolve(RunFolders.server(cell)).resolve("neoforge-1-installer.jar").apply { parentFile.mkdirs() }.apply { writeText("installer") }
        val arclightJar = dir.resolve("arclight.jar")
        ZipOutputStream(arclightJar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/installer.json"))
            zip.write("""{"installer": {"neoforge": "1", "neoforgeHash": "${Downloads.sha1(installer)}"}}""".toByteArray())
            zip.closeEntry()
        }

        prepare(cell) {
            arclight.set(ArclightDownload("http://127.0.0.1:1/arclight.jar", "cached.jar", "neoforge", null))
            overrides.put(IntegrationArtifacts.ARCLIGHT_JAR_PROPERTY, arclightJar)
        }

        assertFalse(dir.resolve("cache/cached.jar").exists())
        val failure = assertThrows(GradleException::class.java) {
            prepare(cell) { arclight.set(ArclightDownload("http://127.0.0.1:1/arclight.jar", "cached.jar", "neoforge", null)) }
        }
        assertTrue("set the Gradle property addon.arclight.jar to its path" in failure.message.orEmpty(), failure.message)
    }

    /**
     * Checks that the Arclight Fabric server of Cobblemon gets Fabric Loader's dependency override for Cobblemon, and
     * that the other overrides of the file stay.
     */
    @Test
    fun arclightFabricCobblemonOverridesTheLoaderDependency() {
        val cell = Cell(Platform.ARCLIGHT_FABRIC, Integration.COBBLEMON)
        val file = dir.resolve(RunFolders.server(cell)).resolve("config/fabric_loader_dependencies.json")
        file.parentFile.mkdirs()
        file.writeText("""{"version": 1, "overrides": {"other": {"+depends": {"x": "*"}}}}""")

        prepare(cell) {
            fabricLoaderOverride.set(true)
        }

        val overrides = (JsonSlurper().parse(file) as Map<*, *>)["overrides"] as Map<*, *>
        assertEquals(mapOf("-depends" to mapOf("fabricloader" to "")), overrides["cobblemon"])
        assertEquals(mapOf("+depends" to mapOf("x" to "*")), overrides["other"])
        assertFalse(dir.resolve(RunFolders.server(Cell.DEFAULT)).resolve("config/fabric_loader_dependencies.json").exists())
    }

    /**
     * Runs a prepare task for a cell, with the folders and ports of the cell and no mods.
     *
     * @param cell the cell
     * @param configure sets the inputs of the task
     */
    private fun prepare(cell: Cell, configure: PrepareAddonRun.() -> Unit = {}) {
        val task = project.tasks.register("prepare${prepares++}", PrepareAddonRun::class.java).get()
        task.cellId.set(cell.id)
        task.serverDirectory.set(dir.resolve(RunFolders.server(cell)))
        task.clientDirectory.set(dir.resolve(RunFolders.client(cell)))
        task.serverPort.set(RunNetwork.DEFAULT.serverPort(cell))
        task.rconPort.set(RunNetwork.DEFAULT.rconPort(cell))
        task.downloadCache.set(dir.resolve("cache"))
        task.configure()
        task.prepare()
    }

    /**
     * Reads the RCON password of a `server.properties`.
     *
     * @param properties the file
     * @return the password
     */
    private fun password(properties: File): String = properties.readLines().single { it.startsWith("rcon.password=") }.substringAfter('=').also {
        assertNotEquals("", it)
    }

    /**
     * Writes a small jar outside the game folders.
     *
     * @param name the file name
     * @return the jar
     */
    private fun jar(name: String): File {
        val file = dir.resolve("sources").resolve(name)
        file.parentFile.mkdirs()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("$name.txt"))
            zip.write(name.toByteArray())
            zip.closeEntry()
        }

        return file
    }

    private companion object {
        val FIRST_RUN_OPTIONS = setOf("onboardAccessibility:false", "narrator:0", "tutorialStep:none", "skipMultiplayerWarning:true", "joinedFirstServer:true")
        val OWNER_ONLY: Set<PosixFilePermission> = PosixFilePermissions.fromString("rw-------")
    }
}
