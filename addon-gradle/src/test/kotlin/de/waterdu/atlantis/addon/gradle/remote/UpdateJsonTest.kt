package de.waterdu.atlantis.addon.gradle.remote

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Tests the update JSON merge that Atlantis' build and the addon plugin share.
 */
class UpdateJsonTest {

    private val existing = UpdateJson.parse(
        """
        {
          "homepage": "https://waterdu.de/",
          "promos": { "1.21.1-latest": "9.1.0", "1.21.1-recommended": "9.1.0", "1.20.1-latest": "8.0.0" },
          "1.21.1": { "9.1.0": "Changelog for 9.1.0", "9.0.0": "Changelog for 9.0.0" },
          "1.20.1": { "8.0.0": "Changelog for 8.0.0" }
        }
        """.trimIndent()
    )

    /**
     * Checks that a new version becomes the first changelog entry and `<mc>-latest`.
     */
    @Test
    fun addsNewVersion() {
        val merged = UpdateJson.merge(existing, release("9.2.0", recommended = false), force = false)

        assertEquals(listOf("9.2.0", "9.1.0", "9.0.0"), entries(merged, "1.21.1").keys.toList())
        assertEquals("Changelog for 9.2.0", entries(merged, "1.21.1")["9.2.0"])
        assertEquals("9.2.0", entries(merged, "promos")["1.21.1-latest"])
        assertEquals("9.1.0", entries(merged, "promos")["1.21.1-recommended"])
    }

    /**
     * Checks that a recommended version also becomes `<mc>-recommended`.
     */
    @Test
    fun setsRecommended() {
        val merged = UpdateJson.merge(existing, release("9.2.0", recommended = true), force = false)

        assertEquals("9.2.0", entries(merged, "promos")["1.21.1-latest"])
        assertEquals("9.2.0", entries(merged, "promos")["1.21.1-recommended"])
    }

    /**
     * Checks that a version that the file already lists is refused without force, and replaced with force.
     */
    @Test
    fun refusesExistingVersionWithoutForce() {
        assertThrows<GradleException> { UpdateJson.merge(existing, release("9.1.0", recommended = true), force = false) }

        val merged = UpdateJson.merge(existing, release("9.1.0", recommended = true), force = true)
        assertEquals(listOf("9.1.0", "9.0.0"), entries(merged, "1.21.1").keys.toList())
        assertEquals("Changelog for 9.1.0 (new)", entries(merged, "1.21.1")["9.1.0"])
    }

    /**
     * Checks that the merge keeps the homepage, the promos and the changelogs of other Minecraft versions.
     */
    @Test
    fun keepsOtherEntries() {
        val merged = UpdateJson.merge(existing, release("9.2.0", recommended = true), force = false)

        assertEquals("https://waterdu.de/", merged["homepage"])
        assertEquals("8.0.0", entries(merged, "promos")["1.20.1-latest"])
        assertEquals(mapOf("8.0.0" to "Changelog for 8.0.0"), entries(merged, "1.20.1"))
        assertEquals(listOf("homepage", "promos", "1.21.1", "1.20.1"), merged.keys.toList())
    }

    /**
     * Checks that an empty start produces a complete file, and that the written file parses back to the same entries.
     */
    @Test
    fun startsFromEmptyFile() {
        val merged = UpdateJson.merge(UpdateJson.parse(null), release("1.0.0", recommended = true).copy(homepage = "https://example.com/"), force = false)

        assertEquals(listOf("homepage", "promos", "1.21.1"), merged.keys.toList())
        assertEquals(mapOf("1.21.1-latest" to "1.0.0", "1.21.1-recommended" to "1.0.0"), entries(merged, "promos"))
        assertEquals(merged, UpdateJson.parse(UpdateJson.write(merged)))
    }

    /**
     * Checks that a hotfix of an older line adds its changelog but does not move the promos back.
     */
    @Test
    fun keepsHigherPromosForOlderHotfix() {
        val merged = UpdateJson.merge(existing, release("9.0.1", recommended = true), force = false)

        assertEquals("Changelog for 9.0.1", entries(merged, "1.21.1")["9.0.1"])
        assertEquals("9.1.0", entries(merged, "promos")["1.21.1-latest"])
        assertEquals("9.1.0", entries(merged, "promos")["1.21.1-recommended"])
    }

    /**
     * Checks that the SHA-1 is the lowercase hex of the UTF-8 text.
     */
    @Test
    fun hashesText() {
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", UpdateJson.sha1(""))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", UpdateJson.sha1("abc"))
    }

    /**
     * Checks the default of the recommended flag.
     */
    @Test
    fun recommendsReleasesByDefault() {
        assertTrue(UpdateJson.isRecommendedByDefault("1.2.0"))
        assertTrue(UpdateJson.isRecommendedByDefault("1.2.0+build-5"))
        assertFalse(UpdateJson.isRecommendedByDefault("1.2.0-beta.1"))
    }

    /**
     * Checks that the changelog section of a version stops at the next heading of the same level.
     */
    @Test
    fun findsChangelogSection() {
        val markdown = """
            # Changelog

            ## [1.1.0] - 2026-11-01
            - Newer

            ## 1.0.0
            ### Fixed
            - First fix

            ## 0.9.0
            - Older
        """.trimIndent()

        assertEquals("- Newer", UpdateJson.changelogSection(markdown, "1.1.0"))
        assertEquals("### Fixed\n- First fix", UpdateJson.changelogSection(markdown, "1.0.0"))
        assertNull(UpdateJson.changelogSection(markdown, "1.0"))
    }

    /**
     * Checks that lines in a code block neither start nor end a section, whatever fence the block has, and that a
     * shorter fence, another fence or a fence with text does not close it.
     */
    @Test
    fun aChangelogSectionKeepsItsCodeBlocks() {
        val body = """
            ```md
            ## 1.1.0
            ```
            ````toml
            # Enable it
            ```
            # Still in the block
            ~~~~
            ````
            ~~~ sh
            # A comment
            ~~~ sh
            ## 0.9.0
            ~~~
            - Last line
        """.trimIndent()
        val markdown = "```\n## 1.0.0\nAn example\n```\n\n## 1.0.0\n$body\n\n## 0.9.0\n- Older\n"

        assertEquals(body, UpdateJson.changelogSection(markdown, "1.0.0"))
        assertEquals("- Older", UpdateJson.changelogSection(markdown, "0.9.0"))
        assertNull(UpdateJson.changelogSection(markdown, "1.1.0"))
    }

    /**
     * Checks that a line with inline code that starts with three backticks does not open a code block.
     */
    @Test
    fun inlineCodeOpensNoCodeBlock() {
        assertEquals("```a``` is new", UpdateJson.changelogSection("## 1.0.0\n```a``` is new\n## 0.9.0\n- Older", "1.0.0"))
    }

    /**
     * Checks that `<mc>-latest` moves from `beta9` to `beta10`.
     */
    @Test
    fun movesLatestToATwoDigitBeta() {
        val nine = UpdateJson.merge(emptyMap(), release("1.0.0-beta9", false), false)
        val ten = UpdateJson.merge(nine, release("1.0.0-beta10", false), false)

        assertEquals("1.0.0-beta10", entries(ten, "promos")["1.21.1-latest"])
    }

    /**
     * Creates a release for Minecraft 1.21.1.
     *
     * @param version the version of the release
     * @param recommended whether the release is recommended
     * @return the release
     */
    private fun release(version: String, recommended: Boolean) = UpdateRelease(
        version = version,
        minecraft = listOf("1.21.1"),
        changelog = if (version in existing["1.21.1"] as Map<*, *>) "Changelog for $version (new)" else "Changelog for $version",
        recommended = recommended,
        homepage = null
    )

    /**
     * Reads a nested object of an update JSON.
     *
     * @param json the update JSON
     * @param key the key of the object
     * @return the entries of the object
     */
    private fun entries(json: Map<String, Any?>, key: String): Map<*, *> = json[key] as Map<*, *>
}
