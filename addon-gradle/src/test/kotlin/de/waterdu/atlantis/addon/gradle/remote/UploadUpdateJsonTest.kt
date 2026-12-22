package de.waterdu.atlantis.addon.gradle.remote

import com.jcraft.jsch.SftpException
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests the replacement of remote files with [putAtomic], and [UploadUpdateJson], against a [FakeSftp].
 */
class UploadUpdateJsonTest {

    @TempDir
    lateinit var dir: File

    private val updates: File get() = dir.resolve("updates")

    /**
     * Writes a new update JSON that was made from the text `old`.
     */
    @BeforeEach
    fun generate() {
        updates.mkdirs()
        updates.resolve("example.json").writeText("new")
        updates.resolve("example.json.source").writeText(UpdateJson.sha1("old"))
    }

    /**
     * Checks that a server that announces `posix-rename@openssh.com` always has the target, and gets one rename.
     */
    @Test
    fun aServerWithPosixRenameAlwaysHasTheTarget() {
        val sftp = FakeSftp(posixRename = true).apply { write(TARGET, "old") }

        sftp.putAtomic(updates.resolve("example.json").path, TARGET)

        assertEquals("new", sftp.text(TARGET))
        assertTrue(sftp.states.all { TARGET in it }, "the target is there after each step: ${sftp.operations}")
        assertEquals(listOf(TARGET), sftp.paths())
    }

    /**
     * Checks that a server whose rename replaces files without the announcement always has the target too.
     */
    @Test
    fun aServerWhoseRenameReplacesAlwaysHasTheTarget() {
        val sftp = FakeSftp(renameReplaces = true).apply { write(TARGET, "old") }

        sftp.putAtomic(updates.resolve("example.json").path, TARGET)

        assertEquals("new", sftp.text(TARGET))
        assertTrue(sftp.states.all { TARGET in it }, "the target is there after each step: ${sftp.operations}")
    }

    /**
     * Checks that a server that refuses to replace a file gets the rename pair, and that nothing stays behind.
     */
    @Test
    fun aServerThatRefusesToReplaceGetsTheRenamePair() {
        val sftp = FakeSftp().apply { write(TARGET, "old") }

        sftp.putAtomic(updates.resolve("example.json").path, TARGET)

        assertEquals("new", sftp.text(TARGET))
        assertEquals(listOf(TARGET), sftp.paths())
    }

    /**
     * Checks that the old file comes back at once if the server refuses the second rename.
     */
    @Test
    fun aRefusedSecondRenameBringsTheOldFileBack() {
        val sftp = FakeSftp().apply {
            write(TARGET, "old")
            refuseRename = { old, _ -> ".part-" in old }
        }

        assertThrows(SftpException::class.java) { sftp.putAtomic(updates.resolve("example.json").path, TARGET) }

        assertEquals("old", sftp.text(TARGET))
        assertEquals(listOf(TARGET), sftp.paths())
    }

    /**
     * Checks that an upload whose new file is live passes although the server refuses to delete the old copy, and that the
     * next task that reads the folder deletes it.
     */
    @Test
    fun aRefusedDeletionOfTheOldCopyDoesNotFailTheUpload() {
        val sftp = FakeSftp().apply {
            write(TARGET, "old")
            refuseDeletion = { ".old-" in it }
        }

        sftp.putAtomic(updates.resolve("example.json").path, TARGET)
        assertEquals("new", sftp.text(TARGET))
        assertEquals(2, sftp.paths().size)

        sftp.refuseDeletion = { false }
        restoreTask(dryRun = false).restore(sftp)
        assertEquals(listOf(TARGET), sftp.paths())
        assertEquals("new", sftp.text(TARGET))
    }

    /**
     * Checks the message if another publisher restores the old copy between the two renames: the file is there, so the
     * message does not name an old copy.
     */
    @Test
    fun anotherPublisherBetweenTheRenamesGivesItsOwnMessage() {
        val sftp = FakeSftp().apply { write(TARGET, "old") }
        sftp.beforeOperation = { operation ->
            val copy = sftp.paths().firstOrNull { ".old-" in it }
            if (copy != null && operation.startsWith("rename $TARGET.part-")) {
                sftp.delete(copy)
                sftp.write(TARGET, "old")
            }
        }

        val error = assertThrows(GradleException::class.java) { sftp.putAtomic(updates.resolve("example.json").path, TARGET) }

        assertTrue("another upload" in error.message.orEmpty(), error.message)
        assertFalse(".old-" in error.message.orEmpty(), error.message)
        assertEquals("old", sftp.text(TARGET))
        assertEquals(listOf(TARGET), sftp.paths())
    }

    /**
     * Checks that `restoreUpdateJson` restores the file, and that its dry run finds the old copy and writes nothing.
     */
    @Test
    fun restoreUpdateJsonWritesNothingInADryRun() {
        val sftp = FakeSftp().apply { write("$TARGET.old-0123abcd", "old") }

        restoreTask(dryRun = true).restore(sftp)
        assertEquals(listOf("$TARGET.old-0123abcd"), sftp.paths())
        assertEquals(listOf("ls $ROOT"), sftp.operations)

        restoreTask(dryRun = false).restore(sftp)
        assertEquals(listOf(TARGET), sftp.paths())
        assertEquals("old", sftp.text(TARGET))
    }

    /**
     * Checks that a login without a user and a password fails with the names of the Gradle properties to set, before the
     * task connects.
     */
    @Test
    fun aMissingLoginNamesItsProperties() {
        val task = restoreTask(dryRun = false)
        task.host.set("own.example")
        task.port.set(22)
        task.loginProperties.set("addon.updates.sftp")

        val error = assertThrows(GradleException::class.java) { task.restore() }

        assertTrue("addon.updates.sftp.user and addon.updates.sftp.password" in error.message.orEmpty(), error.message)
        assertFalse("addon.updates.sftp.host" in error.message.orEmpty(), error.message)
    }

    /**
     * Breaks the connection at each step of an upload, before and after the effect of the step, and checks that the
     * same upload on a new connection ends with the new file and no old copy, whatever the server supports.
     */
    @Test
    fun aRetryWorksAfterALossAtEachStep() {
        for (server in listOf(FakeSftp(), FakeSftp(renameReplaces = true), FakeSftp(posixRename = true))) {
            for (afterEffect in listOf(false, true)) {
                var step = 0
                while (true) {
                    server.paths().forEach(server::delete)
                    server.write(TARGET, "old")
                    server.connect(step, afterEffect)
                    val finished = runCatching { task().upload(server) }.isSuccess
                    if (finished && step >= server.operations.size) {
                        break
                    }

                    server.connect(-1, false)
                    task().upload(server)
                    assertEquals("new", server.text(TARGET), "after a loss at step $step")
                    assertFalse(server.paths().any { ".old-" in it }, "after a loss at step $step: ${server.paths()}")
                    step++
                }
                assertTrue(step > 3, "the upload has steps to break")
            }
        }
    }

    /**
     * Checks that a dry run finds the old copy of an interrupted replacement, does not call the file changed, and
     * writes nothing.
     */
    @Test
    fun aDryRunReadsTheOldCopyAndWritesNothing() {
        val sftp = FakeSftp().apply { write("$TARGET.old-0123abcd", "old") }

        task(dryRun = true).upload(sftp)

        assertEquals(listOf("$TARGET.old-0123abcd"), sftp.paths())
        assertTrue(sftp.states.isEmpty(), "${sftp.operations}")
    }

    /**
     * Checks that the upload stops, also with `-Pforce`, if the server refuses to restore the old copy.
     */
    @Test
    fun aFailedRestoreStopsTheUpload() {
        val sftp = FakeSftp().apply {
            write("$TARGET.old-0123abcd", "old")
            refuseRename = { old, _ -> ".old-" in old }
        }

        val error = assertThrows(GradleException::class.java) { task(force = true).upload(sftp) }

        assertTrue("$TARGET.old-0123abcd" in error.message.orEmpty(), error.message)
        assertEquals(listOf("$TARGET.old-0123abcd"), sftp.paths())
    }

    /**
     * Checks that the newest of several old copies is restored, and that old copies next to their file are deleted.
     */
    @Test
    fun theNewestOldCopyIsRestored() {
        val sftp = FakeSftp().apply {
            write("$TARGET.old-ffffffff", "older")
            write("$TARGET.old-00000000", "old")
        }

        task().upload(sftp)

        assertEquals("new", sftp.text(TARGET))
        assertEquals(listOf(TARGET), sftp.paths())
    }

    /**
     * Checks that a file that another publish changed is still refused.
     */
    @Test
    fun aChangedRemoteFileIsRefused() {
        val sftp = FakeSftp().apply { write(TARGET, "changed by another publish") }

        val error = assertThrows(GradleException::class.java) { task().upload(sftp) }

        assertTrue("changed on the server" in error.message.orEmpty(), error.message)
        assertEquals("changed by another publish", sftp.text(TARGET))
    }

    /**
     * Makes the task under test.
     *
     * @param dryRun whether the task writes nothing
     * @param force whether the task replaces a changed file
     * @return the task
     */
    private fun task(dryRun: Boolean = false, force: Boolean = false): UploadUpdateJson {
        val project = ProjectBuilder.builder().withProjectDir(dir.resolve("project").apply { mkdirs() }).build()
        return project.tasks.create("uploadUpdateJson", UploadUpdateJson::class.java).also { task ->
            task.updates.set(updates)
            task.remotePath.set(ROOT)
            task.host.set("example.com")
            task.dryRun.set(dryRun)
            task.force.set(force)
        }
    }

    /**
     * Makes a task that restores the update JSON.
     *
     * @param dryRun whether the task writes nothing
     * @return the task
     */
    private fun restoreTask(dryRun: Boolean): RestoreUpdateJson =
        ProjectBuilder.builder().withProjectDir(dir.resolve("project").apply { mkdirs() }).build().tasks.create("restoreUpdateJson", RestoreUpdateJson::class.java).also { task ->
            task.remotePath.set(ROOT)
            task.dryRun.set(dryRun)
        }

    private companion object {
        const val ROOT = "www/updates"
        const val TARGET = "$ROOT/example.json"
    }
}
