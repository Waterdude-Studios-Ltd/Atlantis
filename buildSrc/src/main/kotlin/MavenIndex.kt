import com.jcraft.jsch.ChannelSftp
import de.waterdu.atlantis.addon.gradle.remote.VersionOrder
import groovy.json.JsonOutput
import groovy.xml.XmlParser
import org.gradle.api.logging.Logger
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Generates the `index.html` of a Maven repository from the contents of the server. The page lists every artifact
 * with its version history and dependency snippets that the user can copy. The page shows Gradle plugin markers as
 * plugins, in place of the artifact that they point to. The page does not show the versions below the floor that
 * [SHOWN_FROM] gives an artifact, and does not list an artifact that has no version to show.
 */
object MavenIndex {

    private const val METADATA = "maven-metadata.xml"
    private const val INDEX = "index.html"
    private const val TEMPLATE = "maven-index.html"
    private const val DATA_PLACEHOLDER = "__MAVEN_INDEX_DATA__"
    private const val PLUGIN_MARKER = ".gradle.plugin"

    /**
     * The lowest version that the page shows, by artifact. `de.waterdu.atlantis:atlantis` holds the legacy versions
     * 5.5.12 to 5.6.0, and the universal jar from 9.4.0.
     */
    private val SHOWN_FROM = mapOf("de.waterdu.atlantis:atlantis" to "9")
    private val CHECKSUM = Regex("\\.(md5|sha1|sha256|sha512|asc)$")
    private val DATE = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC)

    fun update(sftp: ChannelSftp, root: String, view: RepositoryView, repositoryUrl: String, output: File, dryRun: Boolean, logger: Logger) {
        val (html, count) = render(view, repositoryUrl)
        output.parentFile.mkdirs()
        output.writeText(html)

        if (dryRun) {
            logger.lifecycle("Would upload the index of $count artifact(s), preview at ${output.toURI()}")
        } else {
            sftp.put(output.path, "${root.trimEnd('/')}/$INDEX")
            logger.lifecycle("Updated the index of $count artifact(s)")
        }
    }

    fun render(view: RepositoryView, repositoryUrl: String): Pair<String, Int> {
        val described = crawl(view, "").map { describe(view, it) }
        val byCoordinate = described.associateBy { "${it["group"]}:${it["artifact"]}" }
        val artifacts = described.map { artifact ->
            val implementation = byCoordinate[artifact["implementation"]] ?: return@map artifact
            artifact + mapOf("name" to implementation["name"], "description" to (implementation["description"] ?: artifact["description"]))
        }
        val hidden = artifacts.mapNotNull { it["implementation"] as String? }.toSet()
        val listed = artifacts
            .filter { "${it["group"]}:${it["artifact"]}" !in hidden && (it["versions"] as List<*>).isNotEmpty() }
            .sortedWith(
                compareBy<Map<String, Any?>> { it["plugin"] == null }
                    .thenByDescending { ((it["versions"] as List<*>).first() as Map<*, *>)["date"] as String }
                    .thenBy { it["group"] as String }
                    .thenBy { it["artifact"] as String }
            )

        val data = mapOf(
            "repository" to repositoryUrl.trimEnd('/'),
            "generated" to DATE.format(Instant.now()),
            "artifacts" to listed
        )
        val template = MavenIndex::class.java.getResourceAsStream("/$TEMPLATE")!!.use { it.readBytes().decodeToString() }
        return template.replace(DATA_PLACEHOLDER, JsonOutput.toJson(data).replace("</", "<\\/")) to listed.size
    }

    private fun crawl(view: RepositoryView, directory: String): List<String> {
        val entries = view.list(directory)
        if (entries.any { it.name == METADATA }) {
            return listOf(directory)
        }
        return entries
            .filter { it.directory && !it.name.startsWith(".") }
            .sortedBy { it.name }
            .flatMap { crawl(view, if (directory.isEmpty()) it.name else "$directory/${it.name}") }
    }

    private fun describe(view: RepositoryView, directory: String): Map<String, Any?> {
        val metadata = XmlParser().parseText(view.read("$directory/$METADATA")!!)
        val group = metadata.text("groupId")!!
        val artifact = metadata.text("artifactId")!!
        val listed = metadata.versions()
        val folders = view.list(directory).filter { it.directory }.map { it.name }
        val floor = SHOWN_FROM["$group:$artifact"]

        val shown = (listed + folders.filterNot { it in listed }).filter { floor == null || VersionOrder.compare(it, floor) >= 0 }
        val versions = shown.mapNotNull { version ->
            val files = view.list("$directory/$version").filter { !it.directory && !CHECKSUM.containsMatchIn(it.name) }
            val pom = files.firstOrNull { it.name.endsWith(".pom") } ?: return@mapNotNull null
            mapOf(
                "version" to version,
                "date" to DATE.format(Instant.ofEpochSecond(pom.modified)),
                "files" to files.map { it.name }.sortedWith(compareBy({ !it.endsWith(".jar") || it.contains("-sources") }, { it }))
            )
        }.sortedWith { a, b -> VersionOrder.compare(b["version"] as String, a["version"] as String) }

        val names = versions.map { it["version"] as String }
        val latest = VersionOrder.highest(names.filter(VersionOrder::isRelease)) ?: VersionOrder.highest(names)
        val pom = latest?.let { version -> view.read("$directory/$version/$artifact-$version.pom") }?.let { XmlParser().parseText(it) }
        val isMarker = artifact.endsWith(PLUGIN_MARKER) && artifact.removeSuffix(PLUGIN_MARKER) == group
        val implementation = if (isMarker) {
            pom?.elements("dependency")?.firstOrNull()?.let { "${it.text("groupId")}:${it.text("artifactId")}" }
        } else {
            null
        }

        return mapOf(
            "group" to group,
            "artifact" to artifact,
            "name" to (pom?.text("name") ?: if (isMarker) group else artifact),
            "description" to pom?.text("description"),
            "plugin" to if (isMarker) group else null,
            "implementation" to implementation,
            "latest" to (latest?.takeIf { version -> versions.any { it["version"] == version } } ?: versions.firstOrNull()?.get("version")),
            "versions" to versions
        )
    }

}
