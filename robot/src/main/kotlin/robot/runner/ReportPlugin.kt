package robot.runner

import io.cucumber.plugin.ConcurrentEventListener
import io.cucumber.plugin.event.EventPublisher
import io.cucumber.plugin.event.PickleStepTestStep
import io.cucumber.plugin.event.Status
import io.cucumber.plugin.event.TestCaseFinished
import io.cucumber.plugin.event.TestStepFinished
import robot.ScenarioResult
import java.io.File

/**
 * Gives the result of each scenario to the report of the cell. Cucumber makes it by its class name.
 */
class ReportPlugin : ConcurrentEventListener {

    private var failedStep: String? = null

    /**
     * Listens to the ends of the steps and scenarios.
     *
     * @param publisher the events of Cucumber
     */
    override fun setEventPublisher(publisher: EventPublisher) {
        publisher.registerHandlerFor(TestStepFinished::class.java, ::onStep)
        publisher.registerHandlerFor(TestCaseFinished::class.java, ::onScenario)
    }

    /**
     * Remembers the first step of a scenario that did not pass.
     *
     * @param event the end of a step
     */
    private fun onStep(event: TestStepFinished) {
        if (failedStep == null && event.result.status != Status.PASSED) {
            failedStep = (event.testStep as? PickleStepTestStep)?.let { it.step.keyword + it.step.text } ?: "The preparation"
        }
    }

    /**
     * Adds the result of a scenario to the report.
     *
     * @param event the end of the scenario
     */
    private fun onScenario(event: TestCaseFinished) {
        val scenario = event.testCase
        val place = "${File(scenario.uri).relativeTo(Stage.plan.features)}:${scenario.location.line}"
        val reason = event.result.error?.message ?: event.result.status.name.lowercase()
        val failure = if (event.result.status == Status.PASSED) null else "$failedStep: $reason"
        Stage.report.add(ScenarioResult(place, scenario.name, Stage.round, event.result.duration.toMillis() / 1000.0, failure))
        failedStep = null
    }
}
