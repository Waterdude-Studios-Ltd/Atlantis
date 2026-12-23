package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonVersions
import org.gradle.api.GradleException
import org.gradle.api.invocation.Gradle
import org.gradle.api.specs.Spec

/**
 * The `addonRuns { }` extension of the settings plugin, in `settings.gradle.kts`. It selects the cells of the run
 * matrix that the addon gets runs for, and the extra mods and plugins that those runs install. Without a selected
 * cell, the addon gets the runs of [Cell.DEFAULT], Fabric with no integration. The selection is locked when the
 * settings are evaluated.
 *
 * @property versions the versions that the runs use, read from the plugin's defaults and the `addon.*` Gradle
 *     properties
 * @property network the ports and the server address of the runs, read from the `addon.runs.*` Gradle properties
 */
class AddonRunsExtension(val versions: AddonVersions, val network: RunNetwork = RunNetwork.DEFAULT) {

    private val selected = mutableSetOf<Cell>()
    private val mods = mutableListOf<ExtraArtifact>()
    private val plugins = mutableListOf<ExtraArtifact>()
    private var locked = false

    /**
     * The selected cells, or [Cell.DEFAULT] if none is selected, in the order of [Cell.valid].
     */
    val cells: Set<Cell>
        get() = if (selected.isEmpty()) setOf(Cell.DEFAULT) else Cell.valid().filter { it in selected }.toSet()

    /**
     * Selects a cell.
     *
     * @param platform the server platform of the cell
     * @param integration the integration of the cell
     * @throws GradleException if the cell cannot run, with the reason, or if the settings are already evaluated
     */
    fun cell(platform: Platform, integration: Integration) {
        checkNotLocked()
        val cell = Cell(platform, integration)
        cell.refusal()?.let { throw GradleException(it) }
        selected += cell
    }

    /**
     * Selects every cell that can run, as given by [Cell.valid].
     *
     * @throws GradleException if the settings are already evaluated
     */
    fun allCells() {
        checkNotLocked()
        selected += Cell.valid()
    }

    /**
     * Adds a mod that the runs of the matching cells install into the `mods` folder of their server and client.
     *
     * A string is a dependency notation, `group:name:version`. To install a local jar, pass a `File`, for example
     * `file("libs/x.jar")`. A mod that the cell already installs, such as Cobblemon in a Cobblemon cell, is not
     * installed again: its Gradle property, such as `addon.cobblemon`, sets its version. In the Fabric dev runs, a mod
     * whose module the addon declares for its run class path is not installed again either. The check does not see a mod
     * that is there only as a dependency of another one, so do not add such a mod: it would load twice.
     *
     * @param cells the filter that selects the cells
     * @param notation the mod, as a dependency notation or a `File`
     * @throws GradleException if the settings are already evaluated, or if the notation is a string without a group
     *     and a name, such as a path
     */
    fun extraMods(cells: Spec<Cell>, notation: Any) {
        checkNotLocked()
        checkNotation(notation, "extraMods")
        mods += ExtraArtifact(cells, notation)
    }

    /**
     * Adds a Bukkit plugin that the runs of the matching cells install into the `plugins` folder of their server.
     *
     * A string is a dependency notation, `group:name:version`. To install a local jar, pass a `File`, for example
     * `file("libs/x.jar")`.
     *
     * @param cells the filter that selects the cells
     * @param notation the plugin, as a dependency notation or a `File`
     * @throws GradleException if the settings are already evaluated, or if the notation is a string without a group
     *     and a name, such as a path
     */
    fun extraPlugins(cells: Spec<Cell>, notation: Any) {
        checkNotLocked()
        checkNotation(notation, "extraPlugins")
        plugins += ExtraArtifact(cells, notation)
    }

    /**
     * Gives the extra mods of a cell.
     *
     * @param cell the cell
     * @return the notations of the mods whose filter matches the cell, in the order they were added
     */
    fun extraModsOf(cell: Cell): List<Any> = mods.filter { it.cells.isSatisfiedBy(cell) }.map { it.notation }

    /**
     * Gives the extra plugins of a cell.
     *
     * @param cell the cell
     * @return the notations of the plugins whose filter matches the cell, in the order they were added
     */
    fun extraPluginsOf(cell: Cell): List<Any> = plugins.filter { it.cells.isSatisfiedBy(cell) }.map { it.notation }

    /**
     * Whether a selected cell runs NeoForge, as its server or as its client, so that the build needs the hidden
     * NeoForge run project.
     */
    val needsNeoForge: Boolean
        get() = cells.any { it.platform.loader == Platform.NEOFORGE }

    /**
     * Locks the selection, so that later changes fail. The settings plugin calls it when the settings are evaluated.
     */
    internal fun lock() {
        locked = true
    }

    /**
     * Fails if the selection is locked.
     *
     * @throws GradleException if the settings are already evaluated
     */
    private fun checkNotLocked() {
        if (locked) {
            throw GradleException("addonRuns can change only in settings.gradle.kts, before the settings are evaluated.")
        }
    }

    /**
     * Fails for a string that Gradle cannot read as a dependency notation, such as a path, because Gradle would fail
     * only when the prepare task runs, with a message that does not name the cause.
     *
     * @param notation the notation
     * @param function the name of the function, for the message
     * @throws GradleException if the notation is a string without a group and a name, or the name of a jar
     */
    private fun checkNotation(notation: Any, function: String) {
        if (notation !is CharSequence) {
            return
        }

        val text = notation.toString()
        if (text.split(':').size < 2 || text.endsWith(".jar", ignoreCase = true)) {
            throw GradleException("$function reads \"$text\" as a dependency notation, group:name:version. To install a file, pass a File, for example file(\"libs/x.jar\").")
        }
    }

    /**
     * An extra mod or plugin and the cells that install it.
     *
     * @property cells the filter that selects the cells
     * @property notation the dependency notation or file
     */
    private data class ExtraArtifact(val cells: Spec<Cell>, val notation: Any)

    companion object {

        /**
         * The name of the extension, in the settings and in the extensions of the build.
         */
        const val NAME = "addonRuns"

        /**
         * Finds the extension of a build, which the settings plugin adds to the extensions of [Gradle].
         *
         * Call it only at configuration time. When Gradle reuses the configuration cache, it does not apply the settings
         * plugin, so the extension is missing when tasks run. A task must get what it needs of the selection as inputs
         * at configuration time.
         *
         * @param gradle the build
         * @return the extension, or `null` if the build does not apply the settings plugin
         */
        fun find(gradle: Gradle): AddonRunsExtension? = gradle.extensions.findByType(AddonRunsExtension::class.java)

        /**
         * Gives the selected cells of a build.
         *
         * Call it only at configuration time, as [find]. When tasks run from a reused configuration cache, it gives
         * [Cell.DEFAULT] whatever the selection is.
         *
         * @param gradle the build
         * @return the cells of the extension, or [Cell.DEFAULT] if the build does not apply the settings plugin
         */
        fun cellsOf(gradle: Gradle): Set<Cell> = find(gradle)?.cells ?: setOf(Cell.DEFAULT)
    }
}
