package de.waterdu.atlantis.addon.gradle.runs

import org.gradle.api.tasks.SourceSet

/**
 * The source sets of the Fabric dev runs. The addon itself is on neither run class path: Trident loads it from its
 * output folders.
 *
 * @property server the source set of the dev servers, `addonRun`, whose run class path extends that of `main`
 * @property client the source set of the dev clients, `addonRunClient`, whose run class path extends that of `client`
 */
data class RunSourceSets(val server: SourceSet, val client: SourceSet)
