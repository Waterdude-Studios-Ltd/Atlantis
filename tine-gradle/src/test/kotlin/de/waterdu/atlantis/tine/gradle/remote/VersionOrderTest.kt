package de.waterdu.atlantis.tine.gradle.remote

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
        assertTrue(VersionOrder.compare("9.2", "9.2.0") < 0)
        assertEquals(0, VersionOrder.compare("9.2.0+1.21.1", "9.2.0+1.20.1"))
    }

    /**
     * Checks that a qualified version comes before the same version without a qualifier, and that qualifiers compare
     * part by part.
     */
    @Test
    fun ordersQualifiers() {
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
}
