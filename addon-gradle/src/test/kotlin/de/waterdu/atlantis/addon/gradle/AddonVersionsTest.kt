package de.waterdu.atlantis.addon.gradle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests which SHA-256 [AddonVersions] gives for the files that the runs download.
 */
class AddonVersionsTest {

    /**
     * Checks that every file of the default versions has a SHA-256.
     */
    @Test
    fun theDefaultVersionsHaveChecksums() {
        val checksums = AddonVersions.load { null }.checksums

        val all = listOf(checksums.arclightNeoforge, checksums.arclightFabric, checksums.vault, checksums.essentialsx, checksums.pixelmon)
        all.forEach { assertTrue(Regex("[0-9a-f]{64}").matches(it.orEmpty()), "$it") }
        assertEquals(all.size, all.toSet().size)
    }

    /**
     * Checks that a file whose version a Gradle property overrides has no SHA-256, and that the other files keep theirs.
     */
    @Test
    fun anOverriddenVersionHasNoChecksum() {
        val vault = AddonVersions.load(mapOf("addon.vault" to "1.7.2")::get).checksums
        assertNull(vault.vault)
        assertNotNull(vault.essentialsx)

        val arclight = AddonVersions.load(mapOf("addon.arclightBuild" to "1.0.2")::get).checksums
        assertNull(arclight.arclightNeoforge)
        assertNull(arclight.arclightFabric)
        assertNotNull(arclight.pixelmon)

        val minecraft = AddonVersions.load(mapOf("addon.minecraft" to "1.21.2")::get).checksums
        assertNull(minecraft.pixelmon)
        assertNull(minecraft.arclightNeoforge)
        assertNotNull(minecraft.vault)
    }
}
