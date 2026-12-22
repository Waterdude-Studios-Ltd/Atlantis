package de.waterdu.atlantis.addon.gradle

import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Tests [UpdateSftpSettings].
 */
class UpdateSftpSettingsTest {

    private val shared = mapOf(
        "waterdude.sftp.host" to "shared.example", "waterdude.sftp.port" to "2200", "waterdude.sftp.user" to "shared-user",
        "waterdude.sftp.password" to "shared-password", "waterdude.sftp.updatesPath" to "shared/updates"
    )

    /**
     * Checks that a build without a server of its own takes every setting from the shared properties.
     */
    @Test
    fun withoutAnOwnServerEachSettingIsShared() {
        assertEquals(listOf("shared.example", 2200, "shared-user", "shared-password", "shared/updates"), values(shared))
        assertEquals(listOf("shared.example", 2200, "shared-user", "shared-password", "own"), values(shared + ("addon.updates.sftp.path" to "own")))
        assertEquals(listOf("shared.example", 2222, "shared-user", "shared-password", "shared/updates"), values(shared + ("addon.updates.sftp.port" to "2222")))
    }

    /**
     * Checks that another host than the shared one turns the shared login and port off, so that the shared password never
     * goes to another server.
     */
    @Test
    fun anotherHostNeverGetsTheSharedLogin() {
        assertEquals(listOf("own.example", 22, null, null, "shared/updates"), values(shared + ("addon.updates.sftp.host" to "own.example")))
        assertEquals(listOf("own.example", 22, "own-user", null, "shared/updates"), values(shared + mapOf("addon.updates.sftp.host" to "own.example", "addon.updates.sftp.user" to "own-user")))
        assertEquals(listOf("own.example", 22, null, null, null), values(mapOf("addon.updates.sftp.host" to "own.example", "waterdude.sftp.user" to "shared-user", "waterdude.sftp.password" to "shared-password")))
    }

    /**
     * Checks that the shared host, unset or named again for the addon, keeps the shared settings that the addon does not
     * set.
     */
    @Test
    fun theSharedHostKeepsTheSharedLogin() {
        assertEquals(listOf("Shared.Example", 2200, "shared-user", "shared-password", "shared/updates"), values(shared + ("addon.updates.sftp.host" to "Shared.Example")))
        assertEquals(listOf("shared.example", 2200, "own-user", "shared-password", "shared/updates"), values(shared + ("addon.updates.sftp.user" to "own-user")))
        assertEquals(listOf("shared.example", 2200, "shared-user", "own-password", "shared/updates"), values(shared + ("addon.updates.sftp.password" to "own-password")))
    }

    /**
     * Checks that a build without any setting has the default port and nothing else.
     */
    @Test
    fun nothingIsSet() {
        assertEquals(listOf(null, 22, null, null, null), values(emptyMap()))
        assertNull(values(emptyMap()).first())
    }

    /**
     * Reads the settings.
     *
     * @param properties the Gradle properties
     * @return the host, port, user, password and path
     */
    private fun values(properties: Map<String, String>): List<Any?> {
        val providers = ProjectBuilder.builder().build().providers
        val settings = UpdateSftpSettings { key -> providers.provider { properties[key] } }
        return listOf(settings.host, settings.port, settings.user, settings.password, settings.path).map { it.orNull }
    }
}
