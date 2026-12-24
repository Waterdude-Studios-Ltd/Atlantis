package robot

import java.io.File

/** The words that start a scenario in a feature file. */
private val SCENARIOS = listOf("Scenario:", "Scenario Outline:", "Scenario Template:", "Example:")

/** The words that start the examples of a scenario outline, which can have tags of their own. */
private val EXAMPLES = listOf("Examples:", "Scenarios:")

/**
 * Finds the scenarios of a folder that no cell plays. Such a scenario would never run, and nothing would tell.
 *
 * @param features the folder of the feature files
 * @return the file, line and name of each scenario without the tag of a cell
 */
fun scenariosWithoutCell(features: File): List<String> = features.walk().filter { it.extension == "feature" }.sorted().flatMap { file ->
    val cells = RobotCell.ALL.map { it.tag }
    var featureTags = emptyList<String>()
    var tags = emptyList<String>()
    val without = mutableListOf<String>()
    file.readLines().forEachIndexed { index, text ->
        val line = text.trim()
        when {
            line.startsWith("@") -> tags = tags + line.split(' ')
            line.startsWith("Feature:") -> {
                featureTags = tags
                tags = emptyList()
            }
            EXAMPLES.any(line::startsWith) -> tags = emptyList()
            SCENARIOS.any(line::startsWith) -> {
                if ((featureTags + tags).none { it in cells }) {
                    without += "${file.relativeTo(features)}:${index + 1} ${line.substringAfter(':').trim()}"
                }
                tags = emptyList()
            }
        }
    }
    without
}.toList()

/**
 * Makes the tag expression that chooses the scenarios of a cell.
 *
 * @param cell the cell
 * @param more a tag expression of the caller, or a blank text
 * @return the expression
 */
fun tagExpression(cell: RobotCell, more: String): String = if (more.isBlank()) cell.tag else "${cell.tag} and ($more)"
