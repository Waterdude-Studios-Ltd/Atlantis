import de.waterdu.atlantis.addon.gradle.remote.RemoteFiles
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
     * 5.5.12 to 5.6.0, and the universal jar from 10.0.0. The Tine plugin ends with 9.x, because the addon plugin replaces it,
     * so the page shows neither the plugin nor its implementation.
     */
    private val SHOWN_FROM = mapOf(
        "de.waterdu.atlantis:atlantis" to "9",
        "de.waterdu.atlantis:tine-gradle" to "10",
        "de.waterdu.atlantis.tine:de.waterdu.atlantis.tine.gradle.plugin" to "10"
    )
    private val CHECKSUM = Regex("\\.(md5|sha1|sha256|sha512|asc)$")
    private val DATE = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC)

    /**
     * Renders the page to a local file and uploads it.
     *
     * @param files the files of the server
     * @param root the remote path of the repository
     * @param view the repository to list
     * @param repositoryUrl the public URL of the repository
     * @param output the local file
     * @param dryRun whether to upload nothing
     * @param logger the logger
     */
    fun update(files: RemoteFiles, root: String, view: RepositoryView, repositoryUrl: String, output: File, dryRun: Boolean, logger: Logger) {
        val (html, count) = render(view, repositoryUrl) { folder ->
            logger.warn("The index does not show $folder: it has POMs, but no $METADATA. A publish of the artifact makes it again.")
        }
        output.parentFile.mkdirs()
        output.writeText(html)

        if (dryRun) {
            logger.lifecycle("Would upload the index of $count artifact(s), preview at ${output.toURI()}")
        } else {
            files.put(output, "${root.trimEnd('/')}/$INDEX")
            logger.lifecycle("Updated the index of $count artifact(s)")
        }
    }

    /**
     * Renders the page.
     *
     * @param view the repository to list
     * @param repositoryUrl the public URL of the repository
     * @param onHidden gets the path of each folder that has versions with a POM but no metadata, which the page does not
     *     show
     * @return the page and the number of artifacts on it
     */
    fun render(view: RepositoryView, repositoryUrl: String, onHidden: (String) -> Unit = {}): Pair<String, Int> {
        val described = crawl(view, "", onHidden).map { describe(view, it) }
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

    /**
     * Finds the folders of the artifacts, which have artifact metadata.
     *
     * @param view the repository
     * @param directory the folder to start in
     * @param onHidden gets the path of each folder that has versions with a POM but no metadata
     * @return the folders of the artifacts, sorted
     */
    private fun crawl(view: RepositoryView, directory: String, onHidden: (String) -> Unit): List<String> {
        val entries = view.list(directory)
        if (entries.any { it.name == METADATA }) {
            return listOf(directory)
        }

        val (versions, folders) = entries
            .filter { it.directory && !it.name.startsWith(".") }
            .map { if (directory.isEmpty()) it.name else "$directory/${it.name}" }
            .sorted()
            .partition { folder -> view.list(folder).any { !it.directory && it.name.endsWith(".pom") } }
        if (versions.isNotEmpty()) {
            onHidden(directory)
        }

        return folders.flatMap { crawl(view, it, onHidden) }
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
