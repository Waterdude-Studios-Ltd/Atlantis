package de.waterdu.atlantis.addon.gradle

import org.gradle.api.provider.Provider

/**
 * The SFTP settings of `uploadUpdateJson`, from the Gradle properties `addon.updates.sftp.*`, or from
 * `waterdude.sftp.*` where those of the addon are not set.
 *
 * The shared user, password and port belong to the shared host. If the addon sets another host, they come only from
 * `addon.updates.sftp.*`, so that the shared password never goes to another server, and a missing one is an error. If the
 * host of the addon is not set, or is the shared one, each setting falls back by itself. The path always does.
 *
 * @param property gives a Gradle property
 */
class UpdateSftpSettings(private val property: (String) -> Provider<String>) {

    private val sharedHost: Provider<Boolean> = own("host").zip(shared("host").orElse("")) { own, shared -> own.trim().equals(shared.trim(), ignoreCase = true) }.orElse(true)

    /**
     * The host name of the server.
     */
    val host: Provider<String> = login("host")

    /**
     * The port of the server.
     */
    val port: Provider<Int> = login("port").orElse("22").map(String::toInt)

    /**
     * The user name to log in with.
     */
    val user: Provider<String> = login("user")

    /**
     * The password to log in with.
     */
    val password: Provider<String> = login("password")

    /**
     * The folder of the update JSON on the server.
     */
    val path: Provider<String> = own("path").orElse(shared("updatesPath"))

    /**
     * Gives a setting of the login. It comes from the shared properties only for the shared host.
     *
     * @param key the key of the setting
     * @return the setting
     */
    private fun login(key: String): Provider<String> = own(key).orElse(sharedHost.zip(shared(key)) { isShared, value -> value.takeIf { isShared } })

    /**
     * Gives a property of the addon.
     *
     * @param key the key of the setting
     * @return the property
     */
    private fun own(key: String): Provider<String> = property("$PREFIX.$key")

    /**
     * Gives a shared property.
     *
     * @param key the key of the setting
     * @return the property
     */
    private fun shared(key: String): Provider<String> = property("waterdude.sftp.$key")

    companion object {

        /**
         * The start of the names of the properties of the addon.
         */
        const val PREFIX = "addon.updates.sftp"
    }
}
