package de.waterdu.atlantis.addon.gradle.remote

import groovy.json.JsonGenerator
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.GradleException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.security.MessageDigest

/**
 * A release to merge into an update JSON.
 *
 * @property version the version of the release
 * @property minecraft the Minecraft versions that the release supports, each a key in the update JSON
 * @property changelog the changelog of the release
 * @property recommended whether the release becomes the recommended version for each of [minecraft]
 * @property homepage the homepage to write to the update JSON, or `null` to keep the current one
 */
data class UpdateRelease(
    val version: String,
    val minecraft: List<String>,
    val changelog: String,
    val recommended: Boolean,
    val homepage: String?
)

/**
 * Reads, merges and writes update JSON files in NeoForge's format:
 *
 * ```json
 * {
 *   "homepage": "https://waterdu.de/",
 *   "promos": { "1.21.1-latest": "9.2.0", "1.21.1-recommended": "9.1.0" },
 *   "1.21.1": { "9.2.0": "Changelog for 9.2.0", "9.1.0": "Changelog for 9.1.0" }
 * }
 * ```
 *
 * Atlantis' build and the addon plugin share this object, so that both merge in the same way.
 */
object UpdateJson {

    private const val HOMEPAGE = "homepage"
    private const val PROMOS = "promos"
    private const val USER_AGENT = "Atlantis-addon-Gradle (+https://waterdu.de/)"
    private val TIMEOUT = Duration.ofSeconds(20)
    private val FENCE = Regex("^\\s*(`{3,}|~{3,})(.*)$")

    /**
     * Parses an update JSON.
     *
     * @param text the text of the file, or `null` if there is no file
     * @return the entries of the file in their order, or an empty map if [text] is `null` or blank
     * @throws GradleException if [text] is not a JSON object
     */
    fun parse(text: String?): Map<String, Any?> {
        if (text.isNullOrBlank()) {
            return emptyMap()
        }

        val json = JsonSlurper().parseText(text) as? Map<*, *> ?: throw GradleException("An update JSON must be a JSON object")
        return json.entries.associate { (key, value) -> key.toString() to value }
    }

    /**
     * Merges [release] into [existing]. For each Minecraft version of the release, the merge adds the changelog as the
     * first entry, sets `<mc>-latest` and, if the release is recommended, sets `<mc>-recommended`, but never to a
     * version lower than the one there (see [VersionOrder]), so a hotfix of an older line does not move them back. The
     * merge keeps all other entries.
     *
     * @param existing the current entries of the update JSON
     * @param release the release to merge in
     * @param force whether to replace an entry for the same version that is already in the file
     * @return the merged entries
     * @throws GradleException if the file already lists the version and [force] is `false`
     */
    fun merge(existing: Map<String, Any?>, release: UpdateRelease, force: Boolean): Map<String, Any?> {
        if (release.minecraft.isEmpty()) {
            throw GradleException("An update JSON release needs at least one Minecraft version")
        }

        val conflicts = release.minecraft.filter { mc -> (existing[mc] as? Map<*, *>)?.containsKey(release.version) == true }
        if (conflicts.isNotEmpty() && !force) {
            throw GradleException("The update JSON already lists ${release.version} for ${conflicts.joinToString()}, bump the version or pass -Pforce")
        }

        val promos = LinkedHashMap<String, Any?>()
        (existing[PROMOS] as? Map<*, *>)?.forEach { (key, value) -> promos[key.toString()] = value }

        for (mc in release.minecraft) {
            promos["$mc-latest"] = higher(promos["$mc-latest"], release.version)

            if (release.recommended) {
                promos["$mc-recommended"] = higher(promos["$mc-recommended"], release.version)
            }
        }

        val merged = LinkedHashMap<String, Any?>()
        (release.homepage?.takeIf { it.isNotBlank() } ?: existing[HOMEPAGE])?.let { merged[HOMEPAGE] = it }
        merged[PROMOS] = promos
        existing.filterKeys { it != HOMEPAGE && it != PROMOS }.forEach { (key, value) -> merged[key] = value }

        for (mc in release.minecraft) {
            val changes = LinkedHashMap<String, Any?>()
            changes[release.version] = release.changelog
            (existing[mc] as? Map<*, *>)?.forEach { (key, value) -> if (key != release.version) changes[key.toString()] = value }
            merged[mc] = changes
        }

        return merged
    }

    /**
     * Gets the higher of a promoted version and a new version.
     *
     * @param current the promoted version, or `null` if there is none
     * @param candidate the new version
     * @return the higher version
     */
    private fun higher(current: Any?, candidate: String): String {
        val existing = current?.toString() ?: return candidate
        return if (VersionOrder.compare(candidate, existing) >= 0) candidate else existing
    }

    /**
     * Gets the SHA-1 of a text, as lowercase hex.
     *
     * @param text the text
     * @return the SHA-1
     */
    fun sha1(text: String): String = MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    /**
     * Writes an update JSON as indented text.
     *
     * @param json the entries of the update JSON
     * @return the JSON text, with a trailing line break
     */
    fun write(json: Map<String, Any?>): String {
        val generator = JsonGenerator.Options().disableUnicodeEscaping().build()
        return JsonOutput.prettyPrint(generator.toJson(json), true) + "\n"
    }

    /**
     * Downloads an update JSON. The request sends its own User-Agent, because some web servers, such as the one at
     * waterdu.de, refuse curl's default one.
     *
     * @param url the public URL of the file
     * @return the text of the file, or `null` if the server returns 404
     * @throws GradleException if the server returns another error
     */
    fun fetch(url: String): String? {
        val client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(TIMEOUT)
            .build()
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(TIMEOUT)
            .header("User-Agent", USER_AGENT)
            .GET()
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        return when (response.statusCode()) {
            in 200..299 -> response.body()
            404 -> null
            else -> throw GradleException("Could not read the update JSON at $url: HTTP ${response.statusCode()}")
        }
    }

    /**
     * Finds the section of a Markdown changelog for a version. The section starts at the first heading whose text
     * starts with the version (optionally in brackets or with a `v` prefix), and stops at the next heading of the same
     * or a higher level. Lines in a fenced code block are not headings.
     *
     * @param markdown the Markdown changelog
     * @param version the version to find
     * @return the trimmed body of the section, or `null` if there is no heading for the version
     */
    fun changelogSection(markdown: String, version: String): String? {
        val heading = Regex("^(#{1,6})\\s+\\[?v?${Regex.escape(version)}]?(?![0-9A-Za-z.+-]).*$")
        val lines = markdown.lines()
        val code = codeLines(lines)
        val start = lines.indices.firstOrNull { it !in code && heading.matches(lines[it].trimEnd()) } ?: -1
        if (start < 0) {
            return null
        }

        val level = lines[start].takeWhile { it == '#' }.length
        val end = (start + 1 until lines.size).firstOrNull { index ->
            val line = lines[index]
            val depth = line.takeWhile { it == '#' }.length
            index !in code && depth in 1..level && line.getOrNull(depth)?.isWhitespace() == true
        } ?: lines.size
        return lines.subList(start + 1, end).joinToString("\n").trim()
    }

    /**
     * Finds the lines of the fenced code blocks of a Markdown text, with their fences. As in CommonMark, a block opens
     * with three or more backticks or tildes, closes with at least as many of the same character and no other text, and
     * goes on to the end of the text if nothing closes it. A fence can have any indent, because a list item can hold it.
     *
     * @param lines the lines of the text
     * @return the indices of the lines
     */
    private fun codeLines(lines: List<String>): Set<Int> {
        val code = mutableSetOf<Int>()
        var open: String? = null
        lines.forEachIndexed { index, line ->
            val (fence, text) = FENCE.find(line)?.destructured ?: run {
                if (open != null) code += index
                return@forEachIndexed
            }

            val opened = open
            if (opened == null) {
                if (fence[0] == '`' && '`' in text) {
                    return@forEachIndexed
                }

                open = fence
            } else if (fence[0] == opened[0] && fence.length >= opened.length && text.isBlank()) {
                open = null
            }
            code += index
        }

        return code
    }

    /**
     * Tells if a version is recommended by default. A version is recommended if it has no pre-release qualifier,
     * that is, no `-`.
     *
     * @param version the version to check
     * @return `true` if [version] has no `-`
     */
    fun isRecommendedByDefault(version: String): Boolean = '-' !in version.substringBefore('+')
}
