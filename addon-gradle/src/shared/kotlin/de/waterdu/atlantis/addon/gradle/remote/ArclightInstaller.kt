package de.waterdu.atlantis.addon.gradle.remote

import groovy.json.JsonSlurper
import java.io.File
import java.util.zip.ZipFile

/**
 * Seeds the loader installer that an Arclight server wants on its first launch. Arclight downloads it from its own
 * mirror, which cannot be reached, so the installer is put where Arclight looks for it: the NeoForge installer in the
 * server folder, or the Fabric Loader jar under `libraries`. The version and SHA-1 come from `META-INF/installer.json`
 * in the Arclight jar. It also gives the name and the download URL of an Arclight server jar. Atlantis' own Arclight
 * runs and the Arclight runs of addons use it.
 */
object ArclightInstaller {

    /**
     * Gives the file name of an Arclight server jar, as the Arclight releases on GitHub name it.
     *
     * @param loader the loader of the Arclight jar, `neoforge` or `fabric`
     * @param minecraft the Minecraft version
     * @param build the build of the Arclight jars in the release, for example `1.0.1-8ec9529`
     * @return the file name, for example `arclight-neoforge-1.21.1-1.0.1-8ec9529.jar`
     */
    fun jarName(loader: String, minecraft: String, build: String): String = "arclight-$loader-$minecraft-$build.jar"

    /**
     * Gives the download URL of an Arclight server jar.
     *
     * @param release the name of the Arclight release on GitHub, for example `FeudalKings/1.0.1`
     * @param loader the loader of the Arclight jar, `neoforge` or `fabric`
     * @param minecraft the Minecraft version
     * @param build the build of the Arclight jars in the release
     * @return the URL
     */
    fun jarUrl(release: String, loader: String, minecraft: String, build: String): String =
        "https://github.com/IzzelAliz/Arclight/releases/download/$release/${jarName(loader, minecraft, build)}"

    /**
     * Puts the loader installer of an Arclight jar into a server folder, unless a file with the right SHA-1 is already
     * there.
     *
     * @param arclightJar the Arclight server jar
     * @param runDir the server folder
     * @param loader the loader of the Arclight jar, `neoforge` or `fabric`
     * @throws org.gradle.api.GradleException if the download fails or gives a file with another SHA-1
     */
    fun seed(arclightJar: File, runDir: File, loader: String) {
        val installer = ZipFile(arclightJar).use { zip ->
            zip.getInputStream(zip.getEntry(INSTALLER_JSON)).use { JsonSlurper().parse(it) as Map<*, *> }
        }["installer"] as Map<*, *>
        val (url, target, hash) = if (loader == FABRIC) {
            val version = installer["fabricLoader"]
            Triple(
                "https://maven.fabricmc.net/net/fabricmc/fabric-loader/$version/fabric-loader-$version.jar",
                runDir.resolve("libraries/net/fabricmc/fabric-loader/$version/fabric-loader-$version.jar"),
                installer["fabricLoaderHash"]
            )
        } else {
            val version = installer["neoforge"]
            Triple(
                "https://maven.neoforged.net/releases/net/neoforged/neoforge/$version/neoforge-$version-installer.jar",
                runDir.resolve("neoforge-$version-installer.jar"),
                installer["neoforgeHash"]
            )
        }

        Downloads.cached(url, target, hash.toString())
    }

    private const val INSTALLER_JSON = "META-INF/installer.json"
    private const val FABRIC = "fabric"
}
