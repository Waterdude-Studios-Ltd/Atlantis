package robot.runner

import io.cucumber.java.After
import io.cucumber.java.Before
import io.cucumber.java.ParameterType
import io.cucumber.java.Scenario
import robot.CheckFailure
import robot.GameSession.Companion.PLAYER
import robot.Sight.Companion.NOTHING
import java.io.File

/**
 * What happens before and after each scenario, and the kinds of words that the steps know.
 */
class Hooks {

    private val session = Stage.session

    /**
     * Brings the player back to the state that each scenario starts from. The robot addon does it on both
     * sides. The client comes first and last, because it can send something until the server is done.
     */
    @Before
    fun reset() {
        session.robot("start again")
        session.command("reset $PLAYER")
        session.settle()
        session.robot("start again")
        session.awaitClient("a player with nothing", { "The client shows ${it.json}" }) {
            it.screen.isEmpty() && it.inventory.isEmpty() && it.party.isEmpty() && it.cursor == NOTHING && !it.creative
        }
    }

    /**
     * Keeps a screenshot and the state of both sides of a failed scenario. A game that is gone leaves only its logs.
     *
     * @param scenario the scenario
     */
    @After
    fun keepEvidence(scenario: Scenario) {
        if (!scenario.isFailed) {
            return
        }

        try {
            val name = scenario.name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
            val file = File(Stage.plan.folder, "screenshots/$name-round-${Stage.round}.png").apply { parentFile.mkdirs() }
            session.robot("screenshot", "file" to file.path)
            scenario.attach(file.readBytes(), "image/png", "What the player sees")
            scenario.log("Screenshot: ${file.relativeTo(Stage.plan.folder)}")
            scenario.log("The client: ${session.client().json}")
            scenario.log("The server: ${session.server().json}")
        } catch (e: CheckFailure) {
            scenario.log("No more evidence: ${e.message}")
        }
    }

    /**
     * An item, by the name that a player reads. The server knows its exact name, so "2 Fire Stones" is fine.
     *
     * @param text the words of the step
     * @return the name of the item
     */
    @ParameterType("[A-Z][A-Za-z'-]*(?: [A-Z][A-Za-z'-]*)*")
    fun item(text: String): Item = Item(NAMES.getOrPut(text) { session.command("item $text")["name"].asString })

    /**
     * A Pokémon, by the name of its species.
     *
     * @param text the word of the step
     * @return the name
     */
    @ParameterType("[A-Z][a-z]+")
    fun pokemon(text: String): Species = Species(text)

    private companion object {
        val NAMES = mutableMapOf<String, String>()
    }
}

/**
 * An item in a step.
 *
 * @property name the name that a player reads
 */
data class Item(val name: String)

/**
 * A Pokémon in a step.
 *
 * @property name the name of its species
 */
data class Species(val name: String)
