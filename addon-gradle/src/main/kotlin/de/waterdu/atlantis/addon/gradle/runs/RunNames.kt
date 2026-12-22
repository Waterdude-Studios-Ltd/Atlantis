package de.waterdu.atlantis.addon.gradle.runs

import org.gradle.api.Project

/**
 * The names of the tasks and IDE runs of the cells. Task names hold the cell, because a task name without it, such as
 * `runServer`, runs in every project of a build.
 */
object RunNames {

    /**
     * Gives the name of the prepare task of a cell.
     *
     * @param cell the cell
     * @return the name, for example `prepareAddonRunNeoforgePixelmon`
     */
    fun prepareTask(cell: Cell): String = "prepareAddonRun${cell.taskSuffix}"

    /**
     * Gives the name of the task that records a cell as the active run, which its server runs depend on.
     *
     * @param cell the cell
     * @return the name, for example `recordActiveRunFabricNone`
     */
    fun activeRunTask(cell: Cell): String = "recordActiveRun${cell.taskSuffix}"

    /**
     * Gives the name of the task that starts the server of a cell.
     *
     * @param cell the cell
     * @return the name, for example `runAddonServerFabricCobblemon`
     */
    fun serverTask(cell: Cell): String = "run${serverRun(cell).replaceFirstChar(Char::uppercaseChar)}"

    /**
     * Gives the name of the task that starts the client that joins the server of a cell.
     *
     * @param cell the cell whose server the client joins
     * @return the name, for example `runAddonClientFabricCobblemon`
     */
    fun clientTask(cell: Cell): String = "run${clientRun(cell).replaceFirstChar(Char::uppercaseChar)}"

    /**
     * Gives the name of the server run of a cell in its run model, such as Loom's runs. The task of the run is
     * [serverTask].
     *
     * @param cell the cell
     * @return the name, for example `addonServerFabricNone`
     */
    fun serverRun(cell: Cell): String = "addonServer${cell.taskSuffix}"

    /**
     * Gives the name of the client run of a cell in its run model. The task of the run is [clientTask].
     *
     * @param cell the cell whose server the client joins
     * @return the name, for example `addonClientFabricNone`
     */
    fun clientRun(cell: Cell): String = "addonClient${cell.taskSuffix}"

    /**
     * Gives the name of the server run of a cell in the IDE.
     *
     * @param project the addon project
     * @param cell the cell
     * @return the name, for example `Addon Server (Fabric, Cobblemon)`, or `Addon Server (Fabric, Cobblemon) (:addon)` in
     *     a subproject
     */
    fun serverIdeName(project: Project, cell: Cell): String = "Addon Server (${cell.displayName})${ideSuffix(project)}"

    /**
     * Gives the name in the IDE of the client run that joins the server of a cell.
     *
     * @param project the addon project
     * @param cell the cell whose server the client joins
     * @return the name, for example `Addon Client (Fabric, Cobblemon)`, or `Addon Client (Fabric, Cobblemon) (:addon)` in
     *     a subproject
     */
    fun clientIdeName(project: Project, cell: Cell): String = "Addon Client (${cell.displayName})${ideSuffix(project)}"

    /**
     * Gives the end of the names in the IDE, in the form that Loom uses. It keeps the runs of two addons of one build
     * apart, because all run configurations are in one folder.
     *
     * @param project the addon project
     * @return the path of the project in parentheses, or an empty string for the root project
     */
    private fun ideSuffix(project: Project): String = if (project == project.rootProject) "" else " (${project.path})"
}
