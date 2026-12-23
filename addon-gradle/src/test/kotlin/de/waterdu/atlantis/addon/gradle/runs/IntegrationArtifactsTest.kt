package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonVersions
import de.waterdu.atlantis.addon.gradle.runs.RunArtifact.Download
import de.waterdu.atlantis.addon.gradle.runs.RunArtifact.Extra
import de.waterdu.atlantis.addon.gradle.runs.RunArtifact.Local
import de.waterdu.atlantis.addon.gradle.runs.RunArtifact.Module
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Tests the mods and plugins that each cell installs on each side.
 */
class IntegrationArtifactsTest {

    private val versions = AddonVersions.load { null }.copy(
        group = "de.waterdu.atlantis",
        atlantis = "10.0.0",
        minecraft = "1.21.1",
        fabricApi = "0.116.17",
        pixelmon = "9.4.2",
        cobblemon = "1.8.3+1.21.1",
        kotlinForForge = "5.10.0",
        vault = "1.7.3",
        essentialsx = "2.21.2"
    )

    /**
     * Checks the mods and plugins of each runtime: the Fabric dev runs get Atlantis and Fabric API from their class
     * path, every other runtime gets the universal Atlantis jar in `mods`, and only Arclight servers get plugins.
     */
    @Test
    fun eachRuntimeGetsItsMods() {
        assertEquals(CellArtifacts(emptyList(), emptyList()), of(Cell.DEFAULT, Side.SERVER))
        assertEquals(CellArtifacts(emptyList(), emptyList()), of(Cell.DEFAULT, Side.CLIENT))

        assertEquals(listOf(Module(UNIVERSAL), Module(FABRIC_API), Module(COBBLEMON_FABRIC)), of(Cell(Platform.FABRIC, Integration.COBBLEMON), Side.SERVER).mods)
        assertEquals(listOf(Module(UNIVERSAL), Module(FABRIC_API), Module(COBBLEMON_FABRIC)), of(Cell(Platform.FABRIC, Integration.COBBLEMON), Side.CLIENT).mods)

        val pixelmon = Download(PIXELMON_URL, "Pixelmon-1.21.1-9.4.2-universal.jar", "addon.pixelmon.jar", versions.checksums.pixelmon)
        assertEquals(listOf(Module(UNIVERSAL), pixelmon), of(Cell(Platform.NEOFORGE, Integration.PIXELMON), Side.SERVER).mods)
        assertEquals(listOf(Module(UNIVERSAL), pixelmon), of(Cell(Platform.ARCLIGHT_NEOFORGE, Integration.PIXELMON), Side.CLIENT).mods)
        assertEquals(listOf(Module(UNIVERSAL), Module(COBBLEMON_NEOFORGE), Module(KOTLIN_FOR_FORGE)), of(Cell(Platform.NEOFORGE, Integration.COBBLEMON), Side.CLIENT).mods)

        val vault = of(Cell(Platform.ARCLIGHT_FABRIC, Integration.VAULT), Side.SERVER)
        assertEquals(listOf(Module(UNIVERSAL), Module(FABRIC_API)), vault.mods)
        val plugins = listOf(
            Download("https://github.com/MilkBowl/Vault/releases/download/1.7.3/Vault.jar", "Vault-1.7.3.jar", "addon.vault.jar", versions.checksums.vault),
            Download("https://github.com/EssentialsX/Essentials/releases/download/2.21.2/EssentialsX-2.21.2.jar", "EssentialsX-2.21.2.jar", "addon.essentialsx.jar", versions.checksums.essentialsx)
        )
        assertEquals(plugins, vault.plugins)
        assertEquals(CellArtifacts(emptyList(), emptyList()), of(Cell(Platform.ARCLIGHT_FABRIC, Integration.VAULT), Side.CLIENT))
        assertEquals(listOf(Module(UNIVERSAL), Module(FABRIC_API), Module(COBBLEMON_FABRIC)), of(Cell(Platform.ARCLIGHT_FABRIC, Integration.COBBLEMON), Side.SERVER).mods)
        assertEquals(listOf(Module(UNIVERSAL), Module(FABRIC_API), Module(COBBLEMON_FABRIC)), of(Cell(Platform.ARCLIGHT_FABRIC, Integration.COBBLEMON), Side.CLIENT).mods)
    }

    /**
     * Checks that `addon.pixelmon.jar` replaces the Pixelmon download on both sides of every Pixelmon cell.
     */
    @Test
    fun pixelmonOverrideIsUsed() {
        val jar = File("/libs/Pixelmon.jar")

        listOf(Cell(Platform.NEOFORGE, Integration.PIXELMON), Cell(Platform.ARCLIGHT_NEOFORGE, Integration.PIXELMON)).forEach { cell ->
            Side.entries.forEach { side ->
                val mods = IntegrationArtifacts.of(cell, side, versions, localJars = mapOf("addon.pixelmon.jar" to jar)).mods
                assertTrue(Local(jar, "addon.pixelmon.jar") in mods, "$cell $side uses the local Pixelmon jar")
                assertFalse(mods.any { it is Download }, "$cell $side downloads nothing")
            }
        }
    }

    /**
     * Checks that a mod whose module is already on the addon's run class path is not installed again in the runs that
     * use that class path, the Fabric dev runs, but still reaches the runs that do not use it. It also checks that a
     * mod is not installed twice when an extra mod repeats an integration.
     */
    @Test
    fun anIntegrationOnTheRunClassPathIsNotAddedAgain() {
        val cobblemon = "com.cobblemon:fabric:1.8.2+1.21.1"
        val classPath = setOf("com.cobblemon:fabric")
        fun mods(cell: Cell, side: Side) = IntegrationArtifacts.of(cell, side, versions, extraMods = listOf(cobblemon), classPathModules = classPath).mods

        assertEquals(emptyList<RunArtifact>(), mods(Cell.DEFAULT, Side.SERVER))
        assertEquals(emptyList<RunArtifact>(), mods(Cell.DEFAULT, Side.CLIENT))
        assertEquals(emptyList<RunArtifact>(), mods(Cell(Platform.ARCLIGHT_FABRIC, Integration.NONE), Side.CLIENT))
        assertEquals(listOf(Module(UNIVERSAL), Module(FABRIC_API), Extra(cobblemon)), mods(Cell(Platform.ARCLIGHT_FABRIC, Integration.NONE), Side.SERVER))
        assertEquals(listOf(Module(UNIVERSAL), Module(FABRIC_API), Module(COBBLEMON_FABRIC)), mods(Cell(Platform.FABRIC, Integration.COBBLEMON), Side.SERVER))
        assertEquals(listOf(Module(UNIVERSAL), Module(FABRIC_API), Module(COBBLEMON_FABRIC)), mods(Cell(Platform.ARCLIGHT_FABRIC, Integration.COBBLEMON), Side.SERVER))
    }

    /**
     * Checks that a module of a configuration of the client is on the class path of the client only, that every other
     * module is on both, and that the names of the remap configurations of the run source sets count as Loom writes
     * them.
     */
    @Test
    fun aClientConfigurationIsOnTheClientClassPathOnly() {
        val both = listOf("runtimeClasspath", "addonRunRuntimeClasspath", "modImplementation", "modApi", "modRuntimeOnly", "modLocalRuntime", "modAddonRunImplementation")
        val clientOnly = listOf("clientRuntimeClasspath", "addonRunClientRuntimeClasspath", "modClientImplementation", "modClientRuntimeOnly", "modAddonRunClientImplementation")
        val neither = listOf("modCompileOnly", "modClientCompileOnly", "compileClasspath")

        for (name in both + clientOnly + neither) {
            assertEquals(name in both, IntegrationArtifacts.isOnClassPath(name, Side.SERVER), "$name server")
            assertEquals(name in both || name in clientOnly, IntegrationArtifacts.isOnClassPath(name, Side.CLIENT), "$name client")
        }
    }

    /**
     * Checks that `addon.vault.jar` and `addon.essentialsx.jar` replace the downloads of the plugins, each on its own.
     */
    @Test
    fun aLocalPluginReplacesItsDownload() {
        val jar = File("/libs/Vault.jar")

        val plugins = IntegrationArtifacts.of(Cell(Platform.ARCLIGHT_NEOFORGE, Integration.VAULT), Side.SERVER, versions, localJars = mapOf("addon.vault.jar" to jar)).plugins

        assertEquals(Local(jar, "addon.vault.jar"), plugins.first())
        assertEquals("addon.essentialsx.jar", (plugins.last() as Download).overrideProperty)
    }

    /**
     * Checks that each Arclight cell gets the SHA-256 of the jar of its own loader.
     */
    @Test
    fun arclightHasTheChecksumOfItsLoader() {
        assertEquals(versions.checksums.arclightNeoforge, IntegrationArtifacts.arclight(Cell(Platform.ARCLIGHT_NEOFORGE, Integration.NONE), versions)?.sha256)
        assertEquals(versions.checksums.arclightFabric, IntegrationArtifacts.arclight(Cell(Platform.ARCLIGHT_FABRIC, Integration.NONE), versions)?.sha256)
        assertTrue(versions.checksums.arclightNeoforge != versions.checksums.arclightFabric)
    }

    /**
     * Checks that extra mods and plugins reach only the cells that their filter selects, and that plugins reach only
     * Arclight servers.
     */
    @Test
    fun extraModsReachOnlyTheirCells() {
        val runs = AddonRunsExtension(versions)
        runs.allCells()
        runs.extraMods({ it.platform.loader == Platform.NEOFORGE }, "example:permissions:1.0")
        runs.extraPlugins({ it.integration == Integration.VAULT || it.platform == Platform.NEOFORGE }, "example:economy:1.0")
        val permissions = Extra("example:permissions:1.0")
        val economy = Extra("example:economy:1.0")

        Cell.valid().forEach { cell ->
            val server = IntegrationArtifacts.of(cell, Side.SERVER, versions, extraMods = runs.extraModsOf(cell), extraPlugins = runs.extraPluginsOf(cell))
            val client = IntegrationArtifacts.of(cell, Side.CLIENT, versions, extraMods = runs.extraModsOf(cell), extraPlugins = runs.extraPluginsOf(cell))
            val neoforge = cell.platform.loader == Platform.NEOFORGE
            assertEquals(neoforge, permissions in server.mods, "$cell server")
            assertEquals(neoforge, permissions in client.mods, "$cell client")
            assertEquals(cell.integration == Integration.VAULT, economy in server.plugins, "$cell server plugins")
            assertFalse(economy in client.plugins, "$cell client plugins")
        }
    }

    /**
     * Checks that an extra mod whose module the cell installs itself is named with the Gradle property of its version,
     * on the side that installs it, and that other extra mods and the modules of other cells are not.
     */
    @Test
    fun anExtraModOfAnOwnModuleNamesItsProperty() {
        val pin = "com.cobblemon:fabric:1.7.0+1.21.1"
        val forge = "maven.modrinth:kotlin-for-forge:5.9.0"
        val fabricApi = "net.fabricmc.fabric-api:fabric-api:0.100.0+1.21.1"
        val universal = "de.waterdu.atlantis:atlantis:9.0.0+1.21.1"
        val other = "example:mod:1.0"
        val extras = listOf(pin, forge, fabricApi, universal, other)

        assertEquals(listOf(pin to "addon.cobblemon", fabricApi to "addon.fabricApi", universal to "addon.atlantis"), IntegrationArtifacts.ownModules(Cell(Platform.FABRIC, Integration.COBBLEMON), extras, versions))
        assertEquals(listOf(forge to "addon.kotlinForForge", universal to "addon.atlantis"), IntegrationArtifacts.ownModules(Cell(Platform.NEOFORGE, Integration.COBBLEMON), extras, versions))
        assertEquals(emptyList<Pair<Any, String>>(), IntegrationArtifacts.ownModules(Cell.DEFAULT, extras, versions), "the Fabric dev runs install no module of their own")
    }

    /**
     * Gives the artifacts of a cell without options.
     *
     * @param cell the cell
     * @param side the side
     * @return the artifacts
     */
    private fun of(cell: Cell, side: Side): CellArtifacts = IntegrationArtifacts.of(cell, side, versions)

    private companion object {
        const val UNIVERSAL = "de.waterdu.atlantis:atlantis:10.0.0+1.21.1"
        const val FABRIC_API = "net.fabricmc.fabric-api:fabric-api:0.116.17+1.21.1"
        const val COBBLEMON_FABRIC = "com.cobblemon:fabric:1.8.3+1.21.1"
        const val COBBLEMON_NEOFORGE = "com.cobblemon:neoforge:1.8.3+1.21.1"
        const val KOTLIN_FOR_FORGE = "maven.modrinth:kotlin-for-forge:5.10.0"
        const val PIXELMON_URL = "https://download.nodecdn.net/containers/reforged/universal/release/Pixelmon-1.21.1-9.4.2-universal.jar"
    }
}
