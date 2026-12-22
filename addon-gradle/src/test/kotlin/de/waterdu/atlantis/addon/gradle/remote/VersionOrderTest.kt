package de.waterdu.atlantis.addon.gradle.remote

import org.apache.maven.artifact.versioning.ComparableVersion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the version order that the Maven upload, the index page and the update JSON share.
 */
class VersionOrderTest {

    /**
     * Checks that numeric parts compare as numbers and that build metadata is ignored.
     */
    @Test
    fun comparesNumbers() {
        assertTrue(VersionOrder.compare("9.10.0", "9.9.0") > 0)
        assertTrue(VersionOrder.compare("9.1.2", "9.2.0") < 0)
        assertEquals(0, VersionOrder.compare("9.2", "9.2.0"))
        assertEquals(0, VersionOrder.compare("9.2.0+1.21.1", "9.2.0+1.20.1"))
    }

    /**
     * Checks that a qualified version comes before the same version without a qualifier, and that qualifiers compare
     * part by part, also where a number follows a word without a dot.
     */
    @Test
    fun ordersQualifiers() {
        assertTrue(VersionOrder.compare("1.0.0-beta9", "1.0.0-beta10") < 0)
        assertTrue(VersionOrder.compare("1.0.0-rc9", "1.0.0-rc10") < 0)
        assertTrue(VersionOrder.compare("1.0.0-rc1", "1.0.0-SNAPSHOT") < 0)
        assertTrue(VersionOrder.compare("1.0.0-alpha10", "1.0.0-beta1") < 0)
        assertTrue(VersionOrder.compare("9.3.0-SNAPSHOT+1.21.1", "9.3.0+1.21.1") < 0)
        assertTrue(VersionOrder.compare("9.3.0-beta.2", "9.3.0-beta.10") < 0)
        assertTrue(VersionOrder.compare("9.3.0-beta.1", "9.2.0") > 0)
    }

    /**
     * Checks snapshots and releases, also with build metadata after the qualifier.
     */
    @Test
    fun detectsSnapshotsAndReleases() {
        assertTrue(VersionOrder.isSnapshot("9.3.0-SNAPSHOT+1.21.1"))
        assertTrue(VersionOrder.isSnapshot("1.0-SNAPSHOT"))
        assertFalse(VersionOrder.isSnapshot("9.3.0+1.21.1"))
        assertTrue(VersionOrder.isRelease("9.3.0+build-5"))
        assertFalse(VersionOrder.isRelease("9.3.0-rc.1+1.21.1"))
    }

    /**
     * Checks that the highest version wins, whatever the order of the input.
     */
    @Test
    fun findsHighest() {
        assertEquals("9.2.0+1.21.1", VersionOrder.highest(listOf("9.1.2+1.21.1", "9.2.0+1.21.1", "9.0.0+1.21.1", "9.2.0-SNAPSHOT+1.21.1")))
        assertNull(VersionOrder.highest(emptyList()))
    }

    /**
     * Checks that the universal jar, published as `de.waterdu.atlantis:atlantis` from 9.4.0, is the latest version
     * and the latest release next to the legacy 5.x versions of that artifact.
     */
    @Test
    fun theUniversalJarIsAboveTheLegacyVersions() {
        val versions = listOf("5.5.12", "5.5.13", "5.5.13b", "5.5.14", "5.5.19", "5.6.0", "9.4.0+1.21.1")

        assertEquals("9.4.0+1.21.1", VersionOrder.highest(versions))
        assertEquals("9.4.0+1.21.1", VersionOrder.highest(versions.filter(VersionOrder::isRelease)))
        assertEquals("5.6.0", VersionOrder.highest(versions.filter { VersionOrder.compare(it, "9") < 0 }))
    }

    /**
     * Compares each pair of a large set of versions with Maven's [ComparableVersion], which NeoForge's update checker
     * uses. The order differs only by the rule that a version with a `-` qualifier comes before the same version without
     * one: Maven puts a qualifier that it does not know (`1.0-dev`), `sp` and a number (`1.0-1`) above the release, and
     * takes `ga`, `final`, `release` and `0` as the release itself. Atlantis takes each version with a `-` as a
     * pre-release that is never recommended, so that a promo never moves from a release to one. Without build metadata,
     * no other pair differs.
     */
    @Test
    fun matchesMavenExceptForQualifiersThatMavenPutsAtOrAboveTheRelease() {
        val versions = versions()
        val differences = sortedSetOf<String>()
        for (a in versions) {
            for (b in versions) {
                val expected = ComparableVersion(a).compareTo(ComparableVersion(b)).compareTo(0)
                val actual = VersionOrder.compare(a, b).compareTo(0)
                if (actual == expected) {
                    continue
                }

                val (release, qualified) = if ('-' in a) b to a else a to b
                assertTrue('-' !in release && '-' in qualified, "$a and $b: Maven gives $expected, Atlantis $actual")
                assertEquals(0, ComparableVersion(release).compareTo(ComparableVersion(qualified.substringBefore('-'))), "$a and $b")
                differences += qualified.substringAfter('-')
            }
        }

        assertTrue(versions.size > 500, "${versions.size} versions")
        assertEquals(sortedSetOf("0", "1", "2", "10", "dev", "dev.2", "final", "ga", "hotfix1", "patch-2", "release", "sp", "sp1"), differences)
    }

    /**
     * Checks that a version with a letter after its number, which the legacy versions of Atlantis have, is above that
     * number, as in Maven, and so above each qualified version of it, which Maven does not do for `5.5.13-1`.
     */
    @Test
    fun aLetterAfterTheNumberIsAboveTheNumber() {
        assertTrue(VersionOrder.compare("5.5.13b", "5.5.13") > 0)
        assertTrue(VersionOrder.compare("5.5.13b", "5.5.14") < 0)
        assertTrue(VersionOrder.compare("5.5.13b", "5.5.13-1") > 0)
        assertTrue(ComparableVersion("5.5.13b") < ComparableVersion("5.5.13-1"))
    }

    /**
     * Checks that the order is a total order over the same versions, because a sort with another one can fail.
     */
    @Test
    fun isATotalOrder() {
        val versions = versions().filterIndexed { index, _ -> index % 5 == 0 } + "5.5.13b" + "5.5.13b-beta1"
        val order = versions.map { a -> versions.map { b -> VersionOrder.compare(a, b).compareTo(0) } }
        for (a in versions.indices) {
            for (b in versions.indices) {
                assertEquals(-order[b][a], order[a][b], "${versions[a]} and ${versions[b]}")
                for (c in versions.indices) {
                    if (order[a][b] <= 0 && order[b][c] <= 0) {
                        assertTrue(order[a][c] <= 0, "${versions[a]}, ${versions[b]} and ${versions[c]}")
                    }
                }
            }
        }
    }

    /**
     * Makes a large set of versions: each number with each qualifier, and versions with a suffix in the number.
     *
     * @return the versions
     */
    private fun versions(): List<String> {
        val numbers = listOf("0.9", "1", "1.0", "1.0.0", "1.0.1", "1.0.10", "1.2", "1.9.0", "1.10.0", "2.0.0", "10.0.0", "2024.12.31", "1.0.20241231235959", "5.5.13", "5.5.14")
        val suffixed = listOf("1.0beta1", "1.0beta10", "1.0b2", "1.0rc10", "1.0.0alpha", "1.0beta1-SNAPSHOT", "1.0rc1.2")
        val qualifiers = listOf(
            "alpha", "alpha1", "alpha.1", "alpha-1", "ALPHA2", "a1", "beta", "beta1", "beta2", "beta9", "beta10", "beta.2", "beta.10", "beta-2", "beta-10", "Beta3", "b9", "b10",
            "milestone1", "m2", "M10", "rc", "rc1", "rc9", "rc10", "rc.1", "RC2", "cr1", "SNAPSHOT", "beta1-SNAPSHOT", "rc.1-SNAPSHOT", "alpha.1.2", "beta.1.10",
            "0", "1", "2", "10", "dev", "dev.2", "hotfix1", "patch-2", "sp", "sp1", "final", "ga", "release"
        )
        return numbers + suffixed + numbers.flatMap { number -> qualifiers.map { "$number-$it" } }
    }
}
