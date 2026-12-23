package de.waterdu.atlantis.addon.gradle.runs

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the settings plugin `de.waterdu.atlantis.addon.settings` in real addon builds.
 */
class AddonSettingsPluginTest {

    /**
     * Checks that the one `addon-gradle` artifact on the settings class path brings both Loom, which the addon plugin
     * applies to the addon project, and ModDevGradle, which the settings plugin applies to the hidden NeoForge project,
     * and that both configure without class loading errors.
     */
    @Test
    fun loomAndModDevGradleLoadFromOneArtifact() {
        val build = AddonBuild("one-artifact")
        build.settingsImports = NEOFORGE_IMPORTS
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.NONE)")

        val output = build.run("projects", ":addon-runs-neoforge:tasks", "--all").output

        assertTrue("PROBE : : loom=true moddev=false" in output, "the addon project applies Loom and not ModDevGradle")
        assertTrue("PROBE :addon-runs-neoforge : loom=false moddev=true" in output, "the hidden project applies ModDevGradle and not Loom")
        assertTrue(Regex("PROBE moddevgradle=\\S*moddev-gradle-2\\.0\\.107\\.jar") in output, "the artifact brings the ModDevGradle version of Atlantis: $output")
        assertTrue("PROBE neoforge=21.1.265" in output, "ModDevGradle has the NeoForge version of the plugin")
    }

    /**
     * Checks that an addon that selects no cell gets Fabric with no integration and today's runs, and that the build
     * has no hidden project and no ModDevGradle, also in an IntelliJ sync. An addon that does not apply the settings
     * plugin, and requests the addon plugin with a version, gets the same.
     */
    @Test
    fun defaultIsFabricNoneWithoutAHiddenProject() {
        val build = AddonBuild("default")
        build.settingsImports = NEOFORGE_IMPORTS
        build.settings = PROBE

        val output = build.run("projects", "tasks", "--all", "--info", "-Didea.sync.active=true").output

        assertTrue("Addon run cells: fabric-none\n" in output, "the addon plugin reads Fabric × None")
        assertFalse(HIDDEN_PROJECT in output, "the build has no hidden project")
        assertFalse(build.dir.resolve(AddonSettingsPlugin.NEOFORGE_RUNS_DIR).exists(), "the plugin makes no hidden project folder")
        assertTrue("PROBE : : loom=true moddev=false" in output, "the addon project applies Loom and not ModDevGradle")
        assertFalse("moddev=true" in output, "no project applies ModDevGradle")
        TODAYS_TASKS.forEach { task -> assertTrue("\n$task - " in output, "the addon project still has $task") }

        val legacy = AddonBuild("without-settings-plugin")
        legacy.settingsPluginRequest = ""
        legacy.addonPluginRequest = "id(\"de.waterdu.atlantis.addon\") version \"${AddonBuild.VERSION}\""
        val legacyOutput = legacy.run("projects", "tasks", "--all", "--info").output
        assertTrue("Addon run cells: fabric-none\n" in legacyOutput, "without the settings plugin, the addon plugin uses Fabric × None")
        TODAYS_TASKS.forEach { task -> assertTrue("\n$task - " in legacyOutput, "without the settings plugin, the addon project still has $task") }
    }

    /**
     * Checks that a cell that runs NeoForge, as its server or as its client, includes the hidden project, and that a
     * cell without NeoForge does not.
     */
    @Test
    fun aNeoForgeCellIncludesTheHiddenProject() {
        val neoforge = AddonBuild("neoforge-pixelmon")
        neoforge.settingsImports = NEOFORGE_IMPORTS
        neoforge.settings = selecting("cell(Platform.NEOFORGE, Integration.PIXELMON)")
        val neoforgeOutput = neoforge.run("projects", "--info").output
        assertTrue(HIDDEN_PROJECT in neoforgeOutput, "NeoForge × Pixelmon includes the hidden project")
        assertTrue(neoforge.dir.resolve(".gradle/addon-runs/neoforge").isDirectory, "the plugin makes the hidden project folder")
        assertTrue("PROBE :addon-runs-neoforge : loom=false moddev=true" in neoforgeOutput, "the hidden project applies ModDevGradle")
        assertTrue("Addon run cells: neoforge-pixelmon\n" in neoforgeOutput, "the addon plugin reads the selection")

        val arclight = AddonBuild("arclight-neoforge-vault")
        arclight.settingsImports = NEOFORGE_IMPORTS
        arclight.settings = selecting("cell(Platform.ARCLIGHT_NEOFORGE, Integration.VAULT)")
        assertTrue(HIDDEN_PROJECT in arclight.run("projects").output, "Arclight NeoForge × Vault includes the hidden project")

        val fabric = AddonBuild("arclight-fabric-vault")
        fabric.settingsImports = NEOFORGE_IMPORTS
        fabric.settings = selecting("cell(Platform.ARCLIGHT_FABRIC, Integration.VAULT)")
        assertFalse(HIDDEN_PROJECT in fabric.run("projects").output, "Arclight Fabric × Vault does not include the hidden project")
        assertFalse(fabric.dir.resolve(".gradle/addon-runs").exists(), "the plugin makes no hidden project folder")
    }

    /**
     * Checks that selecting a cell that cannot run fails the build with the message of the cell.
     */
    @Test
    fun anImpossibleCellFailsWithItsMessage() {
        val build = AddonBuild("impossible")
        build.settingsImports = NEOFORGE_IMPORTS
        build.settings = selecting("cell(Platform.FABRIC, Integration.PIXELMON)")

        val output = build.fail("projects").output

        assertTrue("Pixelmon has no Fabric build, so the cell Fabric × Pixelmon cannot run." in output, "the build names the cell and the reason")
    }

    /**
     * Checks that `allCells()` selects every valid cell and no cell that cannot run.
     */
    @Test
    fun allCellsSkipsTheImpossibleOnes() {
        val build = AddonBuild("all-cells")
        build.settingsImports = NEOFORGE_IMPORTS
        build.settings = selecting("allCells()")

        val output = build.run("projects", "--info").output

        assertTrue("Addon run cells: ${Cell.valid().joinToString()}\n" in output, "the addon plugin reads every valid cell")
        assertTrue(HIDDEN_PROJECT in output, "the build includes the hidden project")
    }

    /**
     * Checks that the build script applies the addon plugin without a version once the settings plugin is applied, and
     * that Gradle refuses a version there.
     */
    @Test
    fun theBuildScriptAppliesTheAddonPluginWithoutAVersion() {
        val build = AddonBuild("plugin-version")
        build.settingsImports = NEOFORGE_IMPORTS
        build.settings = PROBE
        assertTrue("PROBE : : loom=true moddev=false" in build.run("projects").output, "the addon plugin applies without a version")

        build.addonPluginRequest = "id(\"de.waterdu.atlantis.addon\") version \"${AddonBuild.VERSION}\""
        val output = build.fail("projects").output

        assertTrue("already on the classpath with an unknown version" in output, "Gradle refuses a version of the addon plugin")
    }

    /**
     * Checks that an `addon.*` Gradle property overrides a version in the settings and in the projects.
     */
    @Test
    fun versionOverridesReachSettingsAndProjects() {
        val build = AddonBuild("version-overrides")
        build.settingsImports = NEOFORGE_IMPORTS
        build.properties = "addon.neoforge=21.1.200\naddon.cobblemon=1.8.4+1.21.1"
        build.settings = selecting("cell(Platform.NEOFORGE, Integration.COBBLEMON)") + """
            |
            |println("SETTINGS neoforge=" + addonRuns.versions.neoforge + " cobblemon=" + addonRuns.versions.cobblemon)
            """.trimMargin()

        val output = build.run("projects").output

        assertTrue("SETTINGS neoforge=21.1.200 cobblemon=1.8.4+1.21.1" in output, "the settings read the overrides")
        assertTrue("PROBE neoforge=21.1.200" in output, "the hidden project reads the override")
    }

    /**
     * Gives the settings lines that select cells and print the probe.
     *
     * @param selection the lines in `addonRuns { }`
     * @return the lines
     */
    private fun selecting(selection: String): String = """
        |addonRuns {
        |    $selection
        |}
        |
        |$PROBE
        """.trimMargin()

    private companion object {
        const val HIDDEN_PROJECT = "Project ':addon-runs-neoforge'"
        val TODAYS_TASKS = listOf("runAddonServerFabricNone", "runAddonClientFabricNone", "prepareAddonRunFabricNone", "addonReload", "addonStop")

        const val NEOFORGE_IMPORTS = """
            import de.waterdu.atlantis.addon.gradle.runs.Integration
            import de.waterdu.atlantis.addon.gradle.runs.Platform
            import net.neoforged.moddevgradle.dsl.NeoForgeExtension
        """

        val PROBE = """
            |gradle.projectsEvaluated {
            |    rootProject.allprojects {
            |        println("PROBE " + path + " : loom=" + pluginManager.hasPlugin("fabric-loom") + " moddev=" + pluginManager.hasPlugin("net.neoforged.moddev"))
            |    }
            |    rootProject.findProject(":addon-runs-neoforge")?.let { hidden ->
            |        println("PROBE moddevgradle=" + NeoForgeExtension::class.java.protectionDomain.codeSource.location)
            |        println("PROBE neoforge=" + hidden.extensions.getByType(NeoForgeExtension::class.java).version)
            |    }
            |}
            """.trimMargin()
    }
}
