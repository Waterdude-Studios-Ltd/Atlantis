package de.waterdu.atlantis.addon.gradle.runs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.MessageDigest
import java.util.HexFormat

/**
 * Tests the parts of [GenerateAddonIdeaRuns] and [TrackedRuns] that work on files: the "before launch" steps, the marker
 * of the old run configurations and the record of the run configurations that the plugin wrote.
 */
class GenerateAddonIdeaRunsTest {

    @TempDir
    lateinit var dir: File

    /**
     * Checks that a Gradle step with some of the tasks gets all of them, that a step with all of them stays as it is,
     * and that a run configuration without a step gets a new one.
     */
    @Test
    fun aStepWithFewerTasksGetsTheOthers() {
        val older = """<configuration><method v="2"><option name="Make" enabled="true" /><option name="Gradle.BeforeRunTask" enabled="true" tasks=":recordActiveRunFabricNone" externalProjectPath="${'$'}PROJECT_DIR${'$'}" vmOptions="" scriptParameters="" /></method></configuration>"""

        val patched = GenerateAddonIdeaRuns.withBeforeRun(older, BOTH, "")

        assertEquals(older.replace("tasks=\":recordActiveRunFabricNone\"", "tasks=\"$BOTH\""), patched)
        assertEquals(patched, GenerateAddonIdeaRuns.withBeforeRun(patched, BOTH, ""), "a step with all the tasks stays")

        val fresh = GenerateAddonIdeaRuns.withBeforeRun("<configuration><method v=\"2\"><option name=\"Make\" enabled=\"true\" /></method></configuration>", BOTH, "")
        assertEquals(1, Regex("Gradle.BeforeRunTask").findAll(fresh).count())
        assertTrue("tasks=\"$BOTH\"" in fresh, fresh)
    }

    /**
     * Checks that the marker of the old run configurations is read in both of its forms: the single line of the plugin
     * before the lowercase names, and one name per line.
     */
    @Test
    fun theMarkerIsReadInBothForms() {
        assertEquals(
            setOf("Addon_Server.xml", "Addon_Client.xml", "Tine_Server.xml", "Tine_Client.xml"),
            GenerateAddonIdeaRuns.removedNames(listOf("Addon_Server.xml, Addon_Client.xml, Tine_Server.xml, Tine_Client.xml are deleted."))
        )
        assertEquals(setOf("Addon_Server.xml", "addon_Server__Fabric__None_.xml"), GenerateAddonIdeaRuns.removedNames(listOf("Addon_Server.xml", "addon_Server__Fabric__None_.xml", "")))
        assertTrue("addon_Client__Arclight_NeoForge__Vault_.xml" in GenerateAddonIdeaRuns.OLD_RUN_CONFIGURATIONS)
    }

    /**
     * Checks that a file name matches only with its case, also on a file system that ignores case.
     */
    @Test
    fun aFileMatchesOnlyWithItsCase() {
        dir.resolve("Addon_Server__Fabric__None_.xml").writeText("<component />")

        assertEquals(dir.resolve("Addon_Server__Fabric__None_.xml"), GenerateAddonIdeaRuns.exactFile(dir, "Addon_Server__Fabric__None_.xml"))
        assertNull(GenerateAddonIdeaRuns.exactFile(dir, "addon_Server__Fabric__None_.xml"))
    }

    /**
     * Checks that the record deletes a run configuration of a cell that is no longer selected only if it did not
     * change, forgets a changed one without deleting it, keeps the run configurations that are still expected, and
     * survives a write and a read.
     */
    @Test
    fun onlyUnchangedRunsOfOtherCellsAreDeleted() {
        val folder = dir.resolve("runConfigurations").apply { mkdirs() }
        val record = dir.resolve("run-configurations.properties")
        val kept = folder.resolve("Addon_Server__Fabric__None_.xml").apply { writeText("kept") }
        val stale = folder.resolve("Addon_Server__Arclight_Fabric__None_.xml").apply { writeText("stale") }
        val changed = folder.resolve("Addon_Client__Arclight_Fabric__None_.xml").apply { writeText("changed") }
        val own = folder.resolve("Mine.xml").apply { writeText("mine") }
        TrackedRuns.read(record).apply {
            record(kept)
            record(stale)
            record(changed)
            write()
        }
        changed.writeText("the author changed it")

        val tracked = TrackedRuns.read(record)
        val result = tracked.removeStale(folder, setOf(kept.name, "Addon_Client__Fabric__None_.xml"))

        assertEquals(setOf(stale.name to TrackedRuns.StaleRun.DELETED, changed.name to TrackedRuns.StaleRun.KEPT_CHANGED), result.map { (file, result) -> file.name to result }.toSet())
        assertFalse(stale.exists(), "an unchanged run of another cell is deleted")
        assertTrue(changed.isFile, "a changed run stays")
        assertTrue(kept.isFile && own.isFile)
        assertTrue(tracked.isUnchanged(kept))

        tracked.write()
        assertEquals(listOf(kept.name), record.readLines().map { it.substringBefore('=') }, "the record keeps only the run that is still expected")
    }

    /**
     * Checks that a run configuration that Loom wrote in a sync that ended before the plugin recorded its hash stays when
     * its cell is no longer selected, and that the result does not say that it changed.
     */
    @Test
    fun aRunWithoutARecordedHashStays() {
        val folder = dir.resolve("runConfigurations").apply { mkdirs() }
        val tracked = TrackedRuns.read(dir.resolve("run-configurations.properties"))
        tracked.expect("Addon_Client__Fabric__None_.xml")
        val written = folder.resolve("Addon_Client__Fabric__None_.xml").apply { writeText("written by Loom") }

        assertEquals(listOf(written to TrackedRuns.StaleRun.KEPT_UNKNOWN), tracked.removeStale(folder, emptySet()))
        assertTrue(written.isFile)
    }

    /**
     * Checks that a run configuration that Loom writes later in the sync gets its hash after it is written, and that one
     * that Loom does not write is forgotten.
     */
    @Test
    fun expectedRunsGetTheirHashOnceWritten() {
        val folder = dir.resolve("runConfigurations").apply { mkdirs() }
        val tracked = TrackedRuns.read(dir.resolve("run-configurations.properties"))
        tracked.expect("Addon_Client__Fabric__None_.xml")
        tracked.expect("Addon_Server__Fabric__None_.xml")
        val written = folder.resolve("Addon_Client__Fabric__None_.xml").apply { writeText("written by Loom") }

        assertFalse(tracked.isUnchanged(written), "an expected run has no hash yet")
        tracked.recordExpected(folder)

        assertTrue(tracked.isUnchanged(written))
        tracked.write()
        assertEquals(listOf(written.name), dir.resolve("run-configurations.properties").readLines().map { it.substringBefore('=') })
    }

    /**
     * Checks that a run configuration that Loom writes again in its own form, with the attributes in the order of their
     * names, other spaces and `/>` without a space, keeps its hash, that a change of a value does not, and that a hash
     * of the bytes, as an earlier plugin recorded it, still matches.
     */
    @Test
    fun loomsFormKeepsTheHash() {
        val folder = dir.resolve("runConfigurations").apply { mkdirs() }
        val run = folder.resolve("Addon_Server__Fabric__None_.xml")
        run.writeText("<component name=\"ProjectRunConfigurationManager\">\n  <configuration name=\"Addon Server (Fabric, None)\" type=\"Application\">\n    <method v=\"2\">\n      <option name=\"Gradle.BeforeRunTask\" enabled=\"true\" tasks=\"$BOTH\" externalProjectPath=\"${'$'}PROJECT_DIR${'$'}\" vmOptions=\"\" scriptParameters=\"\" />\n    </method>\n  </configuration>\n</component>\n")
        val record = dir.resolve("run-configurations.properties")
        TrackedRuns.read(record).apply {
            record(run)
            write()
        }

        run.writeText("<component name=\"ProjectRunConfigurationManager\"><configuration name=\"Addon Server (Fabric, None)\" type=\"Application\"><method v=\"2\"><option enabled=\"true\" externalProjectPath=\"${'$'}PROJECT_DIR${'$'}\" name=\"Gradle.BeforeRunTask\" scriptParameters=\"\" tasks=\"$BOTH\" vmOptions=\"\"/></method></configuration></component>")
        assertTrue(TrackedRuns.read(record).isUnchanged(run), "Loom's form is no change")

        run.writeText(run.readText().replace(BOTH, ":recordActiveRunFabricNone"))
        assertFalse(TrackedRuns.read(record).isUnchanged(run), "another value is a change")

        val bytes = MessageDigest.getInstance("SHA-256").digest(run.readBytes())
        record.writeText("${run.name}=${HexFormat.of().formatHex(bytes)}\n")
        assertTrue(TrackedRuns.read(record).isUnchanged(run), "a hash of the bytes still matches")
    }

    private companion object {
        const val BOTH = ":prepareAddonRunFabricNone :recordActiveRunFabricNone"
    }
}
