import de.waterdu.atlantis.addon.gradle.remote.FakeSftp
import groovy.json.JsonSlurper
import groovy.xml.XmlParser
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.MessageDigest

/**
 * Tests [UploadMaven] and [UpdateMavenIndex] against a [FakeSftp].
 */
class UploadMavenTest {

    @TempDir
    lateinit var dir: File

    private var projects = 0

    /**
     * Breaks the connection at each step of a publish of 1.1.0, before and after the effect of the step, on a server that
     * replaces files on a rename and on one that does not. The same publish on a new connection must keep 1.0.0 in the
     * metadata, need no `-Pforce`, and leave no old copy.
     */
    @Test
    fun aRetryKeepsEveryVersionAfterALossAtEachStep() {
        for (posixRename in listOf(false, true)) {
            for (afterEffect in listOf(false, true)) {
                var step = 0
                while (true) {
                    val sftp = FakeSftp(posixRename)
                    publish(sftp, "1.0.0")
                    sftp.connect(step, afterEffect)
                    val finished = runCatching { publish(sftp, "1.1.0") }.isSuccess
                    if (finished && step >= sftp.operations.size) {
                        break
                    }

                    sftp.connect(-1, false)
                    publish(sftp, "1.1.0")
                    assertEquals(listOf("1.0.0", "1.1.0"), versions(sftp), "after a loss at step $step")
                    assertEquals("schema of 1.1.0", sftp.text(SCHEMA), "after a loss at step $step")
                    assertEquals("schema of 1.1.0", sftp.text(schemaOf("1.1.0")), "after a loss at step $step")
                    assertFalse(sftp.paths().any { ".old-" in it }, "after a loss at step $step: ${sftp.paths()}")
                    assertEquals(listOf("1.1.0", "1.0.0"), indexed(sftp), "after a loss at step $step")
                    step++
                }
                assertTrue(step > 20, "the publish has steps to break")
            }
        }
    }

    /**
     * Checks that a first publish that broke before its metadata was there runs again without `-Pforce`.
     */
    @Test
    fun aFirstPublishCanRunAgain() {
        val sftp = FakeSftp()
        publish(sftp, "1.0.0")
        sftp.paths().filter { "maven-metadata" in it || it.endsWith(".pom.sha1") }.forEach(sftp::delete)

        publish(sftp, "1.0.0")

        assertEquals(listOf("1.0.0"), versions(sftp))
    }

    /**
     * Checks that lost metadata without an old copy is made again from the version folders, and that a version in them
     * whose files differ is still refused without `-Pforce`.
     */
    @Test
    fun lostMetadataNeverCountsAsNoVersions() {
        val sftp = FakeSftp()
        listOf("1.0.0-beta9", "1.0.0-beta10", "1.0.0").forEach { publish(sftp, it) }
        sftp.paths().filter { "maven-metadata" in it }.forEach(sftp::delete)

        val error = assertThrows(GradleException::class.java) { publish(sftp, "1.0.0", content = "other") }
        assertTrue("Already published" in error.message.orEmpty(), error.message)
        assertNull(sftp.text("$ARTIFACT/maven-metadata.xml"), "a refused publish writes nothing")

        publish(sftp, "1.1.0")

        assertEquals(listOf("1.0.0-beta9", "1.0.0-beta10", "1.0.0", "1.1.0"), versions(sftp))
    }

    /**
     * Checks that a run stops, before it writes anything else, if the server refuses to restore the old metadata, and
     * that a dry run reads the old copy and writes nothing.
     */
    @Test
    fun aFailedRestoreStopsThePublish() {
        val sftp = FakeSftp()
        publish(sftp, "1.0.0")
        val metadata = sftp.text("$ARTIFACT/maven-metadata.xml")!!
        sftp.delete("$ARTIFACT/maven-metadata.xml")
        sftp.write("$ARTIFACT/maven-metadata.xml.old-0123abcd", metadata)
        sftp.refuseRename = { old, _ -> ".old-" in old }
        val before = sftp.paths()

        val error = assertThrows(GradleException::class.java) { publish(sftp, "1.1.0", force = true) }
        assertTrue("maven-metadata.xml.old-0123abcd" in error.message.orEmpty(), error.message)
        assertEquals(before, sftp.paths())

        val conflict = assertThrows(GradleException::class.java) { publish(sftp, "1.0.0", content = "other", dryRun = true) }
        assertTrue("Already published" in conflict.message.orEmpty(), conflict.message)
        publish(sftp, "1.1.0", dryRun = true)
        assertEquals(before, sftp.paths())
    }

    /**
     * Checks that a version that another publisher adds while the files go up stays in the metadata, and that a publisher
     * that adds the same version stops this one before it writes the metadata.
     */
    @Test
    fun aVersionOfAnotherPublisherIsNotLost() {
        val sftp = FakeSftp()
        publish(sftp, "1.0.0")
        val metadata = "$ARTIFACT/maven-metadata.xml"

        val addDuringTheUpload = { server: FakeSftp, version: String ->
            server.beforeOperation = { operation ->
                if (operation.startsWith("put $ARTIFACT/1.1.0/example-1.1.0.jar.part-") && version !in server.text(metadata)!!) {
                    server.write(metadata, server.text(metadata)!!.replace("</versions>", "<version>$version</version></versions>"))
                }
            }
        }

        addDuringTheUpload(sftp, "1.1.0")
        val error = assertThrows(GradleException::class.java) { publish(sftp, "1.1.0") }
        assertTrue("at the same time" in error.message.orEmpty(), error.message)

        val second = FakeSftp().also { publish(it, "1.0.0") }
        addDuringTheUpload(second, "1.2.0")
        publish(second, "1.1.0")
        assertEquals(listOf("1.0.0", "1.2.0", "1.1.0"), versions(second))
        val sha1 = MessageDigest.getInstance("SHA-1").digest(second.text(metadata)!!.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(sha1, second.text("$metadata.sha1"), "the checksum is that of the merged metadata")
    }

    /**
     * Checks that a publish writes nothing if another publisher added the same version after this one compared the files.
     */
    @Test
    fun aVersionThatAnotherPublisherAddedIsNotReplaced() {
        val sftp = FakeSftp()
        publish(sftp, "1.0.0")
        val metadata = "$ARTIFACT/maven-metadata.xml"
        val jar = "$ARTIFACT/1.1.0/example-1.1.0.jar"
        var reads = 0
        sftp.beforeOperation = { operation ->
            if (operation == "get $metadata" && ++reads == 2) {
                sftp.write(jar, "other jar")
                sftp.write(metadata, sftp.text(metadata)!!.replace("</versions>", "<version>1.1.0</version></versions>"))
            }
        }

        val error = assertThrows(GradleException::class.java) { publish(sftp, "1.1.0") }

        assertTrue("at the same time" in error.message.orEmpty(), error.message)
        assertEquals("other jar", sftp.text(jar))
        assertNull(sftp.text("$ARTIFACT/1.1.0/example-1.1.0.pom"), "a file of this publish is on the server")
        assertNull(sftp.text(schemaOf("1.1.0")), "the schema of this publish is on the server")
    }

    /**
     * Checks that `updateMavenIndex` restores an old copy anywhere in the repository, does not list the files of a broken
     * upload, and does not list a folder with POMs but without metadata, such as an old upload by hand, until a publish
     * makes its metadata again.
     */
    @Test
    fun theIndexRestoresOldCopiesAndListsOnlyArtifactsWithMetadata() {
        val sftp = FakeSftp()
        publish(sftp, "1.0.0")
        val jar = "$ARTIFACT/1.0.0/example-1.0.0.jar"
        sftp.write("$jar.old-0123abcd", sftp.text(jar)!!)
        sftp.delete(jar)
        sftp.write("$ARTIFACT/1.0.0/example-1.0.0.pom.part-0123abcd", "half")

        updateIndex(sftp)

        assertEquals("jar of 1.0.0", sftp.text(jar))
        assertEquals(listOf("1.0.0"), indexed(sftp))
        val files = artifacts(sftp).flatMap { it["versions"] as List<*> }.flatMap { (it as Map<*, *>)["files"] as List<*> }
        assertEquals(listOf("example-1.0.0.jar", "example-1.0.0.pom"), files)

        sftp.delete("$ARTIFACT/maven-metadata.xml")
        updateIndex(sftp)
        assertEquals(emptyList<String>(), indexed(sftp))

        publish(sftp, "1.1.0")
        assertEquals(listOf("1.1.0", "1.0.0"), indexed(sftp))
    }

    /**
     * Checks that the index page goes to a temporary name first.
     */
    @Test
    fun theIndexPageIsUploadedAtomically() {
        val sftp = FakeSftp()
        publish(sftp, "1.0.0")
        sftp.connect(-1, false)

        updateIndex(sftp)

        assertTrue(sftp.operations.none { it == "put $MAVEN/index.html" }, "${sftp.operations}")
        assertTrue(sftp.operations.any { it.startsWith("put $MAVEN/index.html.part-") }, "${sftp.operations}")
    }

    /**
     * Checks that only the highest release replaces the public addon schema, that `-Pforce` replaces it anyway, and that
     * a pre-release writes it while there is no release.
     */
    @Test
    fun onlyTheHighestReleaseReplacesTheSchema() {
        val sftp = FakeSftp()
        val expected = listOf(
            "1.0.0-beta1" to "1.0.0-beta1", "1.0.0" to "1.0.0", "1.1.0-beta1" to "1.0.0", "1.1.0" to "1.1.0",
            "1.0.1" to "1.1.0", "1.2.0-SNAPSHOT" to "1.1.0", "1.10.0" to "1.10.0"
        )
        for ((version, schema) in expected) {
            publish(sftp, version)
            assertEquals("schema of $schema", sftp.text(SCHEMA), "after $version")
        }

        publish(sftp, "1.0.2", force = true)
        assertEquals("schema of 1.0.2", sftp.text(SCHEMA))
    }

    /**
     * Checks that each publish uploads the schema of its version, also of a beta, a snapshot and an older release, that the
     * name leaves out build metadata, and that the schemas of the other versions stay.
     */
    @Test
    fun eachPublishUploadsTheSchemaOfItsVersion() {
        val sftp = FakeSftp()
        val versions = listOf("1.0.0-beta1", "1.0.0", "1.1.0", "1.0.1", "1.2.0-SNAPSHOT")
        versions.forEach { publish(sftp, it) }
        publish(sftp, "1.2.0-beta1+1.21.1")

        versions.forEach { assertEquals("schema of $it", sftp.text(schemaOf(it))) }
        assertEquals("schema of 1.2.0-beta1+1.21.1", sftp.text(schemaOf("1.2.0-beta1")))
        assertEquals("schema of 1.1.0", sftp.text(SCHEMA))
    }

    /**
     * Checks that the `$id` of the schema of a version is its own URL, that nothing else in it changes, and that the public
     * schema keeps its `$id`.
     */
    @Test
    fun theSchemaOfAVersionNamesItsOwnUrl() {
        val sftp = FakeSftp()
        val text = """{"${'$'}id": "https://example.com/addon.schema.json", "description": "See https://example.com/addon.schema.json"}"""

        publish(sftp, "1.0.0", schema = text)

        assertEquals(text, sftp.text(SCHEMA))
        assertEquals(text.replaceFirst("addon.schema.json", "addon-1.0.0.schema.json"), sftp.text(schemaOf("1.0.0")))
    }

    /**
     * Checks that another schema for a published version is refused without `-Pforce` before anything is written, that an
     * identical one is not uploaded again, and that the schema of a snapshot is replaced.
     */
    @Test
    fun thePublishedSchemaOfAVersionIsNotReplaced() {
        for (version in listOf("1.0.0", "1.0.0-beta1")) {
            val sftp = FakeSftp()
            publish(sftp, version)
            sftp.connect(-1, false)

            publish(sftp, version)
            assertTrue(sftp.operations.none { it.startsWith("put ${schemaOf(version)}") }, "${sftp.operations}")

            sftp.connect(-1, false)
            val error = assertThrows(GradleException::class.java) { publish(sftp, version, schema = "other") }
            assertTrue("addon-$version.schema.json" in error.message.orEmpty(), error.message)
            assertTrue(sftp.states.isEmpty(), "a refused publish writes nothing")

            publish(sftp, version, schema = "other", force = true)
            assertEquals("other", sftp.text(schemaOf(version)))
        }

        val sftp = FakeSftp()
        publish(sftp, "1.0.0-SNAPSHOT")
        publish(sftp, "1.0.0-SNAPSHOT", schema = "other")
        assertEquals("other", sftp.text(schemaOf("1.0.0-SNAPSHOT")))
    }

    /**
     * Checks that versions that differ only in their build metadata share one published schema: another one is refused
     * without `-Pforce`, and an identical one passes.
     */
    @Test
    fun buildMetadataDoesNotReplaceAPublishedSchema() {
        for ((first, second) in listOf("1.0.0" to "1.0.0+build", "1.0.0+1.21.1" to "1.0.0+build+1.21.1")) {
            val sftp = FakeSftp()
            publish(sftp, first, schema = "published")

            val error = assertThrows(GradleException::class.java) { publish(sftp, second, schema = "other") }
            assertTrue("addon-1.0.0.schema.json" in error.message.orEmpty(), error.message)
            assertEquals("published", sftp.text(schemaOf("1.0.0")))

            publish(sftp, second, schema = "published")
            assertEquals(listOf(first, second), versions(sftp))
        }
    }

    /**
     * Checks that the schema of a version that no metadata lists, because its publish broke, is replaced without
     * `-Pforce`, also if the versions of the artifacts have the Minecraft version as build metadata.
     */
    @Test
    fun theSchemaOfABrokenPublishIsReplaced() {
        for (metadata in listOf("", "+1.21.1")) {
            val sftp = FakeSftp()
            publish(sftp, "1.0.0$metadata")
            sftp.write(schemaOf("1.1.0"), "schema of a broken publish")

            publish(sftp, "1.1.0$metadata")

            assertEquals("schema of 1.1.0$metadata", sftp.text(schemaOf("1.1.0")))
        }
    }

    /**
     * Checks that the schema of a version is on the server before the metadata lists the version, and that a dry run writes
     * no schema.
     */
    @Test
    fun theSchemaIsThereBeforeTheMetadata() {
        val sftp = FakeSftp()
        publish(sftp, "1.0.0-beta1", dryRun = true)
        assertTrue(sftp.paths().isEmpty(), "${sftp.paths()}")

        var metadata = 0
        sftp.beforeOperation = { operation ->
            if (operation.startsWith("put $ARTIFACT/maven-metadata.xml")) {
                metadata++
                assertEquals("schema of 1.0.0-beta1", sftp.text(schemaOf("1.0.0-beta1")))
            }
        }
        publish(sftp, "1.0.0-beta1")

        assertTrue(metadata > 0, "the publish writes metadata")
    }

    /**
     * Stages a version of the artifact and uploads it.
     *
     * @param sftp the server
     * @param version the version
     * @param content the start of the text of the jar
     * @param force whether to replace published versions
     * @param dryRun whether to write nothing
     * @param schema the text of the addon schema
     */
    private fun publish(
        sftp: FakeSftp,
        version: String,
        content: String = "jar",
        force: Boolean = false,
        dryRun: Boolean = false,
        schema: String = "schema of $version"
    ) {
        val staging = dir.resolve("staging").apply { deleteRecursively() }
        val artifact = staging.resolve("de/example/example")
        val folder = artifact.resolve(version).apply { mkdirs() }
        staged(folder.resolve("example-$version.jar"), "$content of $version")
        staged(folder.resolve("example-$version.pom"), "<project><groupId>de.example</groupId><artifactId>example</artifactId><version>$version</version></project>")
        artifact.resolve("maven-metadata.xml").writeText(
            "<metadata><groupId>de.example</groupId><artifactId>example</artifactId><versioning><versions><version>$version</version></versions></versioning></metadata>"
        )
        val schemaFile = dir.resolve("addon.schema.json").apply { writeText(schema) }

        val task = project().tasks.create("uploadMaven", UploadMaven::class.java)
        task.staging.set(staging)
        task.schema.set(schemaFile)
        task.version.set(version)
        task.mavenPath.set(MAVEN)
        task.schemaPath.set(SCHEMA.substringBeforeLast('/'))
        task.repositoryUrl.set("https://example.com/maven")
        task.indexOutput.set(dir.resolve("index.html"))
        task.force.set(force)
        task.dryRun.set(dryRun)
        task.host.set("example.com")
        task.upload(sftp)
    }

    /**
     * Gives the remote path of the schema of a version.
     *
     * @param version the version, without build metadata
     * @return the path
     */
    private fun schemaOf(version: String): String = SCHEMA.replace("addon.", "addon-$version.")

    /**
     * Runs `updateMavenIndex`.
     *
     * @param sftp the server
     */
    private fun updateIndex(sftp: FakeSftp) {
        val task = project().tasks.create("updateMavenIndex", UpdateMavenIndex::class.java)
        task.mavenPath.set(MAVEN)
        task.repositoryUrl.set("https://example.com/maven")
        task.output.set(dir.resolve("index.html"))
        task.dryRun.set(false)
        task.update(sftp)
    }

    /**
     * Makes a project for one task.
     *
     * @return the project
     */
    private fun project() = ProjectBuilder.builder().withProjectDir(dir.resolve("project-${projects++}").apply { mkdirs() }).build()

    /**
     * Writes a staged file and its SHA-1 file.
     *
     * @param file the file
     * @param text the text of the file
     */
    private fun staged(file: File, text: String) {
        file.writeText(text)
        file.resolveSibling("${file.name}.sha1").writeText(MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) })
    }

    /**
     * Reads the versions that the metadata on the server lists.
     *
     * @param sftp the server
     * @return the versions, in order
     */
    private fun versions(sftp: FakeSftp): List<String> = XmlParser().parseText(sftp.text("$ARTIFACT/maven-metadata.xml")!!).versions()

    /**
     * Reads the versions that the index page on the server lists.
     *
     * @param sftp the server
     * @return the versions of the artifact, in order
     */
    private fun indexed(sftp: FakeSftp): List<String> = artifacts(sftp).flatMap { it["versions"] as List<*> }.map { (it as Map<*, *>)["version"] as String }

    /**
     * Reads the artifacts from the data of the index page on the server.
     *
     * @param sftp the server
     * @return the artifacts
     */
    private fun artifacts(sftp: FakeSftp): List<Map<*, *>> {
        val template = MavenIndex::class.java.getResourceAsStream("/maven-index.html")!!.use { it.readBytes().decodeToString() }
        val (prefix, suffix) = template.split("__MAVEN_INDEX_DATA__")
        val data = JsonSlurper().parseText(sftp.text("$MAVEN/index.html")!!.removePrefix(prefix).removeSuffix(suffix)) as Map<*, *>
        return (data["artifacts"] as List<*>).map { it as Map<*, *> }
    }

    private companion object {
        const val MAVEN = "www/maven"
        const val ARTIFACT = "$MAVEN/de/example/example"
        const val SCHEMA = "www/schemas/addon.schema.json"
    }
}
