package robot.runner

import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import robot.CheckFailure
import robot.GameSession.Companion.PLAYER
import robot.GameSession.Companion.STEP_SECONDS
import robot.Sight.Companion.NOTHING
import robot.checkBothSides

/**
 * What a player does with Pokémon. The steps name no Pokémon mod: the robot addon of the mod knows its screens.
 */
class PokemonSteps {

    private val session = Stage.session

    /**
     * Gives the player a Pokémon for the party.
     *
     * @param pokemon the Pokémon
     */
    @Given("the player has a(n) {pokemon}")
    fun has(pokemon: Species) = give(pokemon, NOTHING, false)

    /**
     * Gives the player a Pokémon for the party that holds an item.
     *
     * @param pokemon the Pokémon
     * @param item the item
     */
    @Given("the player has a(n) {pokemon} that holds {item}")
    fun hasWithItem(pokemon: Species, item: Item) = give(pokemon, item.name, false)

    /**
     * Puts a Pokémon into the PC of the player.
     *
     * @param pokemon the Pokémon
     */
    @Given("the PC has a(n) {pokemon}")
    fun inPc(pokemon: Species) = give(pokemon, NOTHING, true)

    /**
     * Gives the player a Pokémon.
     *
     * @param pokemon the Pokémon
     * @param item the name of its item, or [NOTHING]
     * @param stored whether it goes to the PC
     */
    private fun give(pokemon: Species, item: String, stored: Boolean) {
        session.command("pokemon $PLAYER ${pokemon.name} $stored $item")
        if (!stored) {
            session.awaitClient("${pokemon.name} in the party", { "The party has ${it.party}" }) { it.heldBy(pokemon.name) == item }
        }
    }

    /**
     * Lets the test addon refuse each change of a held item.
     */
    @Given("an addon refuses held items")
    fun refuses() {
        session.command("refuse_held_items true")
    }

    /**
     * Lets the test addon allow held items again.
     */
    @When("the addon allows held items again")
    fun allows() {
        session.command("refuse_held_items false")
    }

    /**
     * Clicks the slot next to a Pokémon in the inventory.
     *
     * @param pokemon the Pokémon
     */
    @When("the player clicks the held item slot of {pokemon}")
    fun clicksHeldItemSlot(pokemon: Species) = session.click("held item slot", pokemon.name)

    /**
     * Opens a PC: it stands in front of the player, who looks at it and right-clicks it.
     */
    @When("the player opens the PC")
    fun opensPc() {
        session.lookAt(session.command("place $PLAYER Red PC"))
        session.robot("use")
        session.awaitClient("the PC", { "The screen is '${it.screen}'" }) { it.mode.isNotEmpty() }
        session.settle()
    }

    /**
     * Clicks the mode button of the PC until it shows the held item mode.
     */
    @When("the player switches the PC to held items")
    fun switchesToHeldItems() {
        for (tries in 1..MODES) {
            if (session.client().mode == "Held Item") {
                return
            }
            session.click("mode button", "")
        }
        throw CheckFailure("The PC has no held item mode. The last mode is '${session.client().mode}'.")
    }

    /**
     * Clicks a Pokémon in the PC.
     *
     * @param pokemon the Pokémon
     */
    @When("the player clicks {pokemon}")
    fun clicks(pokemon: Species) = session.click("Pokémon", pokemon.name)

    /**
     * Clicks a Pokémon in the PC while Shift is down.
     *
     * @param pokemon the Pokémon
     */
    @When("the player shift-clicks {pokemon}")
    fun shiftClicks(pokemon: Species) {
        session.robot("hold", "key" to SHIFT)
        clicks(pokemon)
        session.robot("release", "key" to SHIFT)
    }

    /**
     * Checks the item of a Pokémon.
     *
     * @param pokemon the Pokémon
     * @param item the item
     */
    @Then("{pokemon} holds {item}")
    fun holds(pokemon: Species, item: Item) = checkHeldItem(pokemon, item.name)

    /**
     * Checks that a Pokémon holds no item.
     *
     * @param pokemon the Pokémon
     */
    @Then("{pokemon} holds nothing")
    fun holdsNothing(pokemon: Species) = checkHeldItem(pokemon, NOTHING)

    /**
     * Checks the item of a Pokémon on both sides.
     *
     * @param pokemon the Pokémon
     * @param expected the name of the right item, or [NOTHING]
     */
    private fun checkHeldItem(pokemon: Species, expected: String) =
        checkBothSides(pokemon.name, "hold", expected, session.client().heldBy(pokemon.name) ?: "no ${pokemon.name}", session.server().heldBy(pokemon.name) ?: "no ${pokemon.name}")

    /**
     * Sends out the first Pokémon of the party with the key for it, and waits until the player sees it. The player looks at
     * the ground, because the ball flies where the player looks.
     *
     * @param pokemon the Pokémon
     */
    @When("the player sends out {pokemon}")
    fun sendsOut(pokemon: Species) {
        session.lookAt(session.command("ahead $PLAYER"))
        session.robot("press", "control" to "Send Out Pokémon")
        session.await("${pokemon.name} in the world", STEP_SECONDS, { session.robot("sees", "name" to pokemon.name)["seen"].asBoolean }, { it }, { "The player does not see it" })
    }

    /**
     * Takes an item into the hand, looks at a Pokémon in the world and right-clicks it.
     *
     * @param item the item
     * @param pokemon the Pokémon
     */
    @When("the player uses the {item} on {pokemon}")
    fun uses(item: Item, pokemon: Species) {
        session.robot("press", "control" to "Hotbar Slot 1")
        session.awaitClient("${item.name} in the hand", { "The hand holds ${it.hand}" }) { it.hand == item.name }
        session.robot("look at", "name" to pokemon.name)
        session.robot("use")
        session.settle()
    }

    /**
     * Waits until the screen of an evolution opens and the evolution is over. Then the player clicks, which closes the screen.
     */
    @When("the player watches the evolution to its end")
    fun watchesEvolution() {
        session.awaitClient("the start of the evolution", { "The screen is '${it.screen}'" }) { it.evolution.isNotEmpty() }
        session.awaitClient("the end of the evolution", { "It is ${it.evolution}" }, EVOLUTION_SECONDS) { it.evolution != "running" }
        session.robot("use")
        session.awaitClient("the game after the evolution", { "The screen is '${it.screen}'" }) { it.screen.isEmpty() }
        session.settle()
    }

    /**
     * Checks that the party has only one Pokémon, on both sides.
     *
     * @param pokemon the Pokémon
     */
    @Then("the party is one {pokemon}")
    fun partyIs(pokemon: Species) = checkBothSides("The party", "be", pokemon.name, session.client().party.joinToString(", "), session.server().party.joinToString(", "))

    /**
     * Checks that the test addon got an event exactly one time.
     *
     * @param event what the event told
     */
    @Then("an addon was told {string} once")
    fun toldOnce(event: String) {
        val told = session.server().told
        if (told.count { it == event } != 1) {
            throw CheckFailure("An addon must be told \"$event\" once. It was told $told.")
        }
    }

    private companion object {
        const val EVOLUTION_SECONDS = 90L
        const val MODES = 6
        const val SHIFT = 340
    }
}
