import groovy.json.JsonSlurper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests the index page that [MavenIndex] renders, with a repository on disk.
 */
class MavenIndexTest {

    private val legacy = listOf("5.5.12", "5.5.13", "5.5.13b", "5.5.14", "5.5.15", "5.5.16", "5.5.17", "5.5.18", "5.5.19", "5.6.0")

    /**
     * Checks that the page shows `de.waterdu.atlantis:atlantis` from 9.x on, with the universal jar as its latest
     * version, and leaves out the legacy 5.x versions.
     */
    @Test
    fun theAtlantisArtifactShowsOnlyTheUniversalJar(@TempDir directory: File) {
        artifact(directory, "atlantis", legacy + "9.4.0+1.21.1")
        artifact(directory, "atlantis-common", listOf("9.3.4+1.21.1", "9.4.0+1.21.1"))

        val artifacts = render(directory)
        val atlantis = artifacts.single { it["artifact"] == "atlantis" }

        assertEquals("9.4.0+1.21.1", atlantis["latest"])
        assertEquals(listOf("9.4.0+1.21.1"), (atlantis["versions"] as List<*>).map { (it as Map<*, *>)["version"] })
        assertEquals("Atlantis", atlantis["name"])
        assertEquals(listOf("9.4.0+1.21.1", "9.3.4+1.21.1"), (artifacts.single { it["artifact"] == "atlantis-common" }["versions"] as List<*>).map { (it as Map<*, *>)["version"] })
    }

    /**
     * Checks that the page does not list `de.waterdu.atlantis:atlantis` while it has only the legacy 5.x versions.
     */
    @Test
    fun theLegacyArtifactAloneIsNotListed(@TempDir directory: File) {
        artifact(directory, "atlantis", legacy)
        artifact(directory, "atlantis-common", listOf("9.3.4+1.21.1"))

        assertEquals(listOf("atlantis-common"), render(directory).map { it["artifact"] })
    }

    /**
     * Renders the page of the repository and reads the artifacts from its data.
     *
     * @param directory the root of the repository
     * @return the listed artifacts
     */
    private fun render(directory: File): List<Map<*, *>> {
        val (html, count) = MavenIndex.render(RepositoryView.Local(directory), "https://example.com/maven")
        val template = MavenIndex::class.java.getResourceAsStream("/maven-index.html")!!.use { it.readBytes().decodeToString() }
        val (prefix, suffix) = template.split("__MAVEN_INDEX_DATA__")
        val data = JsonSlurper().parseText(html.removePrefix(prefix).removeSuffix(suffix)) as Map<*, *>
        val artifacts = (data["artifacts"] as List<*>).map { it as Map<*, *> }

        assertEquals(count, artifacts.size)
        return artifacts
    }

    /**
     * Writes an artifact of the group `de.waterdu.atlantis` with metadata and a POM for each version.
     *
     * @param directory the root of the repository
     * @param artifact the artifact ID
     * @param versions the versions, oldest first
     */
    private fun artifact(directory: File, artifact: String, versions: List<String>) {
        val folder = directory.resolve("de/waterdu/atlantis/$artifact")
        folder.mkdirs()
        folder.resolve("maven-metadata.xml").writeText(
            """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<metadata>
            |  <groupId>de.waterdu.atlantis</groupId>
            |  <artifactId>$artifact</artifactId>
            |  <versioning>
            |    <versions>
            |${versions.joinToString("\n") { "      <version>$it</version>" }}
            |    </versions>
            |  </versioning>
            |</metadata>
            |""".trimMargin()
        )
        versions.forEachIndexed { index, version ->
            val name = if (version.startsWith("5.")) "Atlantis Legacy" else if (artifact == "atlantis") "Atlantis" else "Atlantis ($artifact)"
            val pom = folder.resolve("$version/$artifact-$version.pom")
            pom.parentFile.mkdirs()
            pom.writeText("<project><groupId>de.waterdu.atlantis</groupId><artifactId>$artifact</artifactId><version>$version</version><name>$name</name></project>")
            pom.setLastModified(1_600_000_000_000L + index * 86_400_000L)
            folder.resolve("$version/$artifact-$version.jar").writeText("")
        }
    }
}
