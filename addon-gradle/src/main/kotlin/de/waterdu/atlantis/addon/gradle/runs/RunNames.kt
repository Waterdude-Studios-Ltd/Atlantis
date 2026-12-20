package de.waterdu.atlantis.addon.gradle.runs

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
     * @param cell the cell
     * @return the name, for example `addon Server (Fabric, Cobblemon)`
     */
    fun serverIdeName(cell: Cell): String = "addon Server (${cell.displayName})"

    /**
     * Gives the name in the IDE of the client run that joins the server of a cell.
     *
     * @param cell the cell whose server the client joins
     * @return the name, for example `addon Client (Fabric, Cobblemon)`
     */
    fun clientIdeName(cell: Cell): String = "addon Client (${cell.displayName})"
}
