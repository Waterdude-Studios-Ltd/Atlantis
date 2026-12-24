package robot

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import games.LaunchSpec
import java.io.File

/**
 * What the runner gets from the Gradle task for one cell.
 *
 * @property cell the cell
 * @property folder the folder of the cell, which gets the game folders and the reports
 * @property server the launch settings of the server
 * @property client the launch settings of the client
 * @property mods the jars for the `mods` folder of both sides
 * @property addons the jars of the robot addons, for the addon folder of both sides
 * @property features the folder of the feature files
 * @property tags a tag expression that chooses scenarios of the cell, or a blank text
 * @property scenario the name of the only scenario to play, or a blank text
 * @property rounds how often the scenarios are played, all with the same games
 */
data class RunPlan(
    val cell: RobotCell,
    val folder: File,
    val server: LaunchSpec,
    val client: LaunchSpec,
    val mods: List<File>,
    val addons: List<File>,
    val features: File,
    val tags: String,
    val scenario: String,
    val rounds: Int,
) {

    /**
     * Writes the plan.
     *
     * @param file the file
     */
    fun write(file: File) {
        val plan = JsonObject()
        plan.addProperty("cell", cell.name)
        plan.addProperty("folder", folder.path)
        plan.add("server", server.toJson())
        plan.add("client", client.toJson())
        plan.add("mods", mods.map { it.path }.toJson())
        plan.add("addons", addons.map { it.path }.toJson())
        plan.addProperty("features", features.path)
        plan.addProperty("tags", tags)
        plan.addProperty("scenario", scenario)
        plan.addProperty("rounds", rounds)
        file.writeText(plan.toString())
    }

    companion object {

        /**
         * Reads a plan.
         *
         * @param file the file
         * @return the plan
         */
        fun read(file: File): RunPlan {
            val plan = JsonParser.parseString(file.readText()).asJsonObject

            return RunPlan(
                RobotCell.parse(plan["cell"].asString).single(),
                File(plan["folder"].asString),
                plan["server"].toLaunchSpec(),
                plan["client"].toLaunchSpec(),
                plan["mods"].toTexts().map(::File),
                plan["addons"].toTexts().map(::File),
                File(plan["features"].asString),
                plan["tags"].asString,
                plan["scenario"].asString,
                plan["rounds"].asInt,
            )
        }

        /**
         * Writes launch settings as JSON.
         *
         * @return the object
         */
        private fun LaunchSpec.toJson(): JsonObject = JsonObject().also {
            it.addProperty("java", java)
            it.addProperty("mainClass", mainClass)
            it.add("classpath", classpath.map { file -> file.path }.toJson())
            it.add("jvmArgs", jvmArgs.toJson())
            it.add("args", args.toJson())
        }

        /**
         * Reads launch settings.
         *
         * @return the settings
         */
        private fun JsonElement.toLaunchSpec(): LaunchSpec = asJsonObject.let {
            LaunchSpec(it["java"].asString, it["mainClass"].asString, it["classpath"].toTexts().map(::File), it["jvmArgs"].toTexts(), it["args"].toTexts())
        }

        /**
         * Writes texts as a JSON array.
         *
         * @return the array
         */
        private fun List<String>.toJson(): JsonArray = JsonArray().also { array -> forEach(array::add) }

        /**
         * Reads a JSON array of texts.
         *
         * @return the texts
         */
        private fun JsonElement.toTexts(): List<String> = asJsonArray.map { it.asString }
    }
}
