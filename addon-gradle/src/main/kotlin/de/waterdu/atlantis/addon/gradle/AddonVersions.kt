package de.waterdu.atlantis.addon.gradle

import java.util.Properties

/**
 * The versions that an addon builds and runs against. Each one defaults to the value in the plugin's
 * `versions.properties`, which comes from the Atlantis release that the plugin was built with. The Gradle property
 * `addon.<key>` overrides each one but [group] and [moddevgradle], for example `addon.neoforge`.
 *
 * @property group the Maven group of Atlantis
 * @property atlantis the version of Atlantis, without the Minecraft version
 * @property java the Java release
 * @property minecraft the Minecraft version
 * @property parchment the version of the Parchment mappings
 * @property fabricLoader the version of Fabric Loader
 * @property fabricApi the version of Fabric API, without the Minecraft version
 * @property neoforge the version of NeoForge
 * @property moddevgradle the version of ModDevGradle that the plugin brings
 * @property pixelmon the version of Pixelmon
 * @property cobblemon the version of Cobblemon, with the Minecraft version
 * @property kotlinForForge the version of Kotlin for Forge, which Cobblemon needs on NeoForge
 * @property arclightRelease the name of the Arclight release on GitHub
 * @property arclightBuild the build of the Arclight jars in that release
 * @property vault the version of the Vault plugin
 * @property essentialsx the version of the EssentialsX plugin
 * @property checksums the SHA-256 of the files that the runs download
 */
data class AddonVersions(
    val group: String,
    val atlantis: String,
    val java: Int,
    val minecraft: String,
    val parchment: String,
    val fabricLoader: String,
    val fabricApi: String,
    val neoforge: String,
    val moddevgradle: String,
    val pixelmon: String,
    val cobblemon: String,
    val kotlinForForge: String,
    val arclightRelease: String,
    val arclightBuild: String,
    val vault: String,
    val essentialsx: String,
    val checksums: RunChecksums
) {

    /**
     * The version of the Atlantis artifacts, with the Minecraft version.
     */
    val atlantisArtifact: String get() = "$atlantis+$minecraft"

    companion object {

        /**
         * Loads the versions. Settings and projects give their own lookup of Gradle properties, so that both read the
         * same defaults and the same overrides.
         *
         * @param property the lookup of a Gradle property by name, which gives `null` if the property is not set
         * @return the versions
         */
        fun load(property: (String) -> String?): AddonVersions {
            val defaults = Properties().apply {
                AddonVersions::class.java.getResourceAsStream("versions.properties").use { load(requireNotNull(it) { "Addon plugin is missing versions.properties" }) }
            }
            fun version(key: String): String = property("addon.$key") ?: requireNotNull(defaults.getProperty(key)) { "Missing version '$key'" }

            /**
             * Gives the SHA-256 of a file, if no Gradle property overrides a version that names the file.
             *
             * @param key the key of the SHA-256
             * @param versions the keys of the versions that name the file
             * @return the SHA-256, or `null` if a version is not the default
             */
            fun checksum(key: String, vararg versions: String): String? =
                defaults.getProperty(key).takeIf { versions.all { version(it) == defaults.getProperty(it) } }

            return AddonVersions(
                group = defaults.getProperty("group"),
                atlantis = version("atlantis"),
                java = version("java").toInt(),
                minecraft = version("minecraft"),
                parchment = version("parchment"),
                fabricLoader = version("fabricLoader"),
                fabricApi = version("fabricApi"),
                neoforge = version("neoforge"),
                moddevgradle = defaults.getProperty("moddevgradle"),
                pixelmon = version("pixelmon"),
                cobblemon = version("cobblemon"),
                kotlinForForge = version("kotlinForForge"),
                arclightRelease = version("arclightRelease"),
                arclightBuild = version("arclightBuild"),
                vault = version("vault"),
                essentialsx = version("essentialsx"),
                checksums = RunChecksums(
                    arclightNeoforge = checksum("arclightNeoforgeSha256", "arclightRelease", "arclightBuild", "minecraft"),
                    arclightFabric = checksum("arclightFabricSha256", "arclightRelease", "arclightBuild", "minecraft"),
                    vault = checksum("vaultSha256", "vault"),
                    essentialsx = checksum("essentialsxSha256", "essentialsx"),
                    pixelmon = checksum("pixelmonSha256", "pixelmon", "minecraft")
                )
            )
        }
    }
}

/**
 * The SHA-256 of the files that the runs download, as hexadecimal digits. Atlantis knows them only for its default
 * versions, so a file whose version the author overrides has `null`, and is not checked.
 *
 * @property arclightNeoforge the SHA-256 of the Arclight jar for NeoForge
 * @property arclightFabric the SHA-256 of the Arclight jar for Fabric
 * @property vault the SHA-256 of the Vault plugin
 * @property essentialsx the SHA-256 of the EssentialsX plugin
 * @property pixelmon the SHA-256 of the Pixelmon mod
 */
data class RunChecksums(
    val arclightNeoforge: String?,
    val arclightFabric: String?,
    val vault: String?,
    val essentialsx: String?,
    val pixelmon: String?
)
