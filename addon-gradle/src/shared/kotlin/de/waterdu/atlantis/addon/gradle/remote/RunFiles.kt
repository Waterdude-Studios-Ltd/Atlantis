package de.waterdu.atlantis.addon.gradle.remote

/**
 * A file that the runs download from its author, because no Maven repository has it.
 *
 * @property url the URL of the file
 * @property fileName the name of the file in the download cache
 */
data class RunFile(val url: String, val fileName: String)

/**
 * The files that the runs of addons and Atlantis' own Arclight runs download. The root `gradle.properties` holds their
 * versions and, for each file, the SHA-256 that [Downloads] checks. After a change of a version, `updateRunChecksums`
 * writes the new SHA-256.
 */
object RunFiles {

    /**
     * The folder in the Gradle home that keeps the downloads of the addon runs.
     */
    const val CACHE = "caches/atlantis/addon-runs"

    /**
     * Gives an Arclight server jar.
     *
     * @param release the name of the Arclight release on GitHub
     * @param build the build of the Arclight jars in the release
     * @param loader the loader of the jar, `neoforge` or `fabric`
     * @param minecraft the Minecraft version
     * @return the file
     */
    fun arclight(release: String, build: String, loader: String, minecraft: String): RunFile =
        RunFile(ArclightInstaller.jarUrl(release, loader, minecraft, build), ArclightInstaller.jarName(loader, minecraft, build))

    /**
     * Gives the Vault plugin.
     *
     * @param version the version
     * @return the file
     */
    fun vault(version: String): RunFile = RunFile("https://github.com/MilkBowl/Vault/releases/download/$version/Vault.jar", "Vault-$version.jar")

    /**
     * Gives the EssentialsX plugin.
     *
     * @param version the version
     * @return the file
     */
    fun essentialsx(version: String): RunFile =
        RunFile("https://github.com/EssentialsX/Essentials/releases/download/$version/EssentialsX-$version.jar", "EssentialsX-$version.jar")

    /**
     * Gives the Pixelmon mod.
     *
     * @param version the version
     * @param minecraft the Minecraft version
     * @return the file
     */
    fun pixelmon(version: String, minecraft: String): RunFile {
        val name = "Pixelmon-$minecraft-$version-universal.jar"
        return RunFile("https://download.nodecdn.net/containers/reforged/universal/release/$name", name)
    }
}
