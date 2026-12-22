package de.waterdu.atlantis.addon.gradle

import de.waterdu.atlantis.addon.gradle.runs.AddonBuild
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the tasks of the update JSON in a real addon build, without a server.
 */
class UpdateTasksTest {

    /**
     * Checks that an upload first restores an interrupted one, before the file is read from its URL, and that
     * `generateUpdateJson` alone needs no server. The builds are Gradle dry runs, so no task runs.
     */
    @Test
    fun anUploadRestoresTheFileFirst() {
        val build = AddonBuild("update-tasks")
        build.files["src/main/resources/addon.json"] = """{"id": "functional", "version": "1.0.0"}"""

        val upload = build.run("uploadUpdateJson", "--dry-run").output
        val generate = build.runAgain("generateUpdateJson", "--dry-run").output

        val order = listOf(":restoreUpdateJson", ":generateUpdateJson", ":uploadUpdateJson")
        assertEquals(order, upload.lines().map { it.substringBefore(" SKIPPED") }.filter { it in order }, upload)
        assertTrue(":generateUpdateJson SKIPPED" in generate, generate)
        assertFalse(":restoreUpdateJson" in generate, generate)
    }
}
