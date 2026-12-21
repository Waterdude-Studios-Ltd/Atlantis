package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonHotswapExtension
import de.waterdu.atlantis.addon.gradle.AddonVersions
import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.jvm.toolchain.JvmVendorSpec

/**
 * The system properties and JVM arguments that the runs of every loader share: the dev addon, Trident's hotswap
 * settings and the JetBrains Runtime of enhanced class redefinition of the server runs, and the file watcher setting of
 * the client runs.
 */
object HotswapArguments {

    /**
     * The system property that names the dev addon, as paths joined by the path separator.
     */
    const val DEV_PROPERTY = "atlantis.trident.dev"

    /**
     * The system property that turns Trident's file watcher on or off.
     */
    const val WATCH_PROPERTY = "atlantis.trident.watch"

    /**
     * The JVM argument that turns Trident's file watcher off. The client runs get it, because a client does not
     * reload its addons.
     */
    const val NO_WATCH = "-D$WATCH_PROPERTY=false"

    /**
     * Gives the JVM arguments of Trident's hotswap settings, plus the arguments of enhanced class redefinition if
     * [AddonHotswapExtension.jbr] is set.
     *
     * @param hotswap the hotswap settings
     * @return the arguments
     */
    fun of(hotswap: AddonHotswapExtension): List<String> = buildList {
        add("-D$HOTSWAP_PROPERTY=true")
        add("-D$WATCH_PROPERTY=${hotswap.watch.get()}")
        hotswap.watchAction.orNull?.let { add("-D$WATCH_ACTION_PROPERTY=$it") }
        if (hotswap.jbr.get()) {
            addAll(listOf("-XX:+IgnoreUnrecognizedVMOptions", "-XX:+AllowEnhancedClassRedefinition"))
        }
    }

    /**
     * Gives a JetBrains Runtime launcher of the addon's Java version.
     *
     * @param project the project of the run tasks
     * @param versions the versions of the runs
     * @return the launcher
     */
    fun jbrLauncher(project: Project, versions: AddonVersions): Provider<JavaLauncher> =
        project.extensions.getByType(JavaToolchainService::class.java).launcherFor {
            languageVersion.set(JavaLanguageVersion.of(versions.java))
            vendor.set(JvmVendorSpec.JETBRAINS)
        }

    private const val HOTSWAP_PROPERTY = "atlantis.trident.hotswap.enabled"
    private const val WATCH_ACTION_PROPERTY = "atlantis.trident.watch.action"
}
