package robot

import java.util.Locale

/**
 * The result of one scenario in one round.
 *
 * @property place the feature file and the line
 * @property name the name of the scenario
 * @property round the round, from 1
 * @property seconds the time that it took
 * @property failure the failed step and why it failed, or `null` for a pass
 */
data class ScenarioResult(val place: String, val name: String, val round: Int, val seconds: Double, val failure: String?)

/**
 * The report of a cell: the results of its scenarios, and notes about things that a reader must know but that failed nothing.
 *
 * @property cell the cell
 * @property rounds the number of rounds that were asked for
 */
class RunReport(private val cell: RobotCell, private val rounds: Int) {

    private val results = mutableListOf<ScenarioResult>()
    private val notes = mutableListOf<String>()

    /** `true` if a scenario failed. */
    val hasFailure: Boolean
        get() = results.any { it.failure != null }

    /**
     * Adds the result of a scenario.
     *
     * @param result the result
     */
    fun add(result: ScenarioResult) {
        results += result
    }

    /**
     * Adds a note.
     *
     * @param text the note
     */
    fun note(text: String) {
        notes += text
    }

    /**
     * Writes the report: a line that starts with `PASS` or `FAIL`, the notes, each failure, and the time of each scenario.
     *
     * @param seconds the time of the whole run, with the start of the games
     * @return the lines
     */
    fun lines(seconds: Long): List<String> {
        val scenarios = results.groupBy { it.place to it.name }
        val failures = results.filter { it.failure != null }
        val played = "${count(scenarios.size, "scenario")} in ${count(rounds, "round")}"
        val first = when {
            results.isEmpty() -> "FAIL ${cell.name} after $seconds s: no scenario has these tags and this name."
            failures.isEmpty() -> "PASS ${cell.name} in $seconds s: $played."
            else -> "FAIL ${cell.name} after $seconds s: ${failures.size} of ${results.size} failed ($played)."
        }

        return listOf(first) +
            notes.map { "  NOTE $it" } +
            failures.map { "  FAIL ${it.place} ${it.name}, round ${it.round}: ${it.failure}" } +
            scenarios.map { (scenario, played) -> "  ${"%5.1f".format(Locale.ROOT, played.map { it.seconds }.average())} s ${scenario.first} ${scenario.second} (${played.count { it.failure == null }} of ${played.size} passed)" }
    }

    /**
     * Writes a number with its noun.
     *
     * @param number the number
     * @param noun the noun in the singular
     * @return the text
     */
    private fun count(number: Int, noun: String): String = if (number == 1) "1 $noun" else "$number ${noun}s"
}
