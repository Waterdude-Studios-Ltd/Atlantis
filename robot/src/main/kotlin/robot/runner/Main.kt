package robot.runner

import games.GameLog
import games.GameProcessStarter
import io.cucumber.core.cli.Main
import robot.CheckFailure
import robot.GameSession
import robot.LocalConnections
import robot.RunPlan
import robot.RunReport
import robot.prepareGameFolders
import robot.tagExpression
import java.io.File
import java.util.regex.Pattern
import kotlin.system.exitProcess

/**
 * What the steps of the running cell share. Cucumber makes the classes with the steps by itself, so they get it from here.
 */
object Stage {

    /** The plan of the cell. */
    lateinit var plan: RunPlan

    /** The games. */
    lateinit var session: GameSession

    /** The report of the cell. */
    lateinit var report: RunReport

    /** The round that is played, from 1. */
    var round = 0
}

/**
 * Writes the lines about the games to the console.
 */
private object ConsoleLog : GameLog {

    /**
     * Writes what happened.
     *
     * @param text the text
     */
    override fun info(text: String) = println("Robot check: $text")

    /**
     * Writes what went wrong.
     *
     * @param text the text
     */
    override fun warn(text: String) = println("Robot check: $text")
}

/**
 * Plays one cell: starts its games, lets Cucumber play the scenarios for each round, stops the games and writes
 * `summary.txt`. The exit code is 1 if the cell failed.
 *
 * @param arguments the file of the [RunPlan]
 */
fun main(arguments: Array<String>) {
    val start = System.currentTimeMillis()
    val plan = RunPlan.read(File(arguments.single()))
    Stage.plan = plan
    Stage.report = RunReport(plan.cell, plan.rounds)
    prepareGameFolders(plan)
    Stage.session = GameSession(plan, GameProcessStarter(ConsoleLog), LocalConnections, ConsoleLog, Stage.report::note)

    val lines = try {
        Stage.session.start()
        for (round in 1..plan.rounds) {
            Stage.round = round
            val status = Main.run(options(plan, round), Stage::class.java.classLoader)
            if (status.toInt() != 0 && !Stage.report.hasFailure) {
                throw CheckFailure("Cucumber ended round $round with the status $status, but no scenario failed.")
            }
        }

        Stage.report.lines(seconds(start))
    } catch (e: CheckFailure) {
        listOf("FAIL ${plan.cell.name} after ${seconds(start)} s: ${e.message}")
    } catch (e: Exception) {
        e.printStackTrace()
        listOf("FAIL ${plan.cell.name} after ${seconds(start)} s: the runner failed with $e.")
    } finally {
        Stage.session.stop()
    }

    File(plan.folder, "summary.txt").writeText(lines.joinToString("\n", postfix = "\n"))
    exitProcess(if (lines.first().startsWith("PASS")) 0 else 1)
}

/**
 * Makes the options of Cucumber for one round.
 *
 * @param plan the plan
 * @param round the round
 * @return the options
 */
private fun options(plan: RunPlan, round: Int): Array<String> {
    val reports = File(plan.folder, "reports").apply { mkdirs() }
    val options = mutableListOf(
        "--glue", "robot.runner",
        "--plugin", "pretty",
        "--plugin", "html:${File(reports, "round-$round.html")}",
        "--plugin", "junit:${File(reports, "round-$round.xml")}",
        "--plugin", ReportPlugin::class.java.name,
        "--tags", tagExpression(plan.cell, plan.tags),
    )
    if (plan.scenario.isNotBlank()) {
        options += listOf("--name", "^${Pattern.quote(plan.scenario)}$")
    }

    return (options + plan.features.path).toTypedArray()
}

/**
 * Gets the time since a moment.
 *
 * @param start the moment, in milliseconds
 * @return the whole seconds
 */
private fun seconds(start: Long): Long = (System.currentTimeMillis() - start) / 1000
