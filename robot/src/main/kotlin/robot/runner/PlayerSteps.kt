package robot.runner

import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import robot.CheckFailure
import robot.GameSession.Companion.PLAYER
import robot.Sight.Companion.NOTHING
import robot.checkBothSides

/**
 * What a player does and sees in every game: the inventory, the cursor and the chat.
 */
class PlayerSteps {

    private val session = Stage.session

    /**
     * Gives the player items.
     *
     * @param count the number
     * @param item the item
     */
    @Given("the player has {int} {item}")
    fun hasItems(count: Int, item: Item) {
        session.command("give $PLAYER $count ${item.name}")
        session.awaitClient("$count ${item.name}", { "The inventory has ${it.inventory}" }) { it.inventory[item.name] == count }
    }

    /**
     * Changes the game mode.
     */
    @Given("the player is in creative mode")
    fun creative() = changeMode("creative", true)

    /**
     * Changes the game mode back.
     */
    @When("the player goes back to survival mode")
    fun survival() = changeMode("survival", false)

    /**
     * Changes the game mode with the command of an operator.
     *
     * @param mode the name of the mode
     * @param creative whether it is creative mode
     */
    private fun changeMode(mode: String, creative: Boolean) {
        session.console("gamemode $mode $PLAYER")
        session.awaitClient("$mode mode", { "The player has another game mode" }) { it.creative == creative }
    }

    /**
     * Opens the inventory with its key.
     */
    @When("the player opens the inventory")
    fun opensInventory() {
        session.robot("press", "control" to INVENTORY)
        session.awaitClient("the inventory", { "The screen is '${it.screen}'" }) { "Inventory" in it.screen }
    }

    /**
     * Closes the inventory with its key.
     */
    @When("the player closes the inventory")
    fun closesInventory() {
        session.robot("press", "control" to INVENTORY)
        session.awaitClient("the end of the inventory", { "The screen is '${it.screen}'" }) { it.screen.isEmpty() }
        session.settle()
    }

    /**
     * Clicks the slot of an item, so that the whole stack goes to the cursor.
     *
     * @param item the item
     */
    @When("the player takes the {item}")
    fun takes(item: Item) {
        session.click("item", item.name)
        session.awaitClient("${item.name} on the cursor", { "The cursor holds ${it.cursor}" }) { it.cursor.substringAfter(' ') == item.name }
    }

    /**
     * Checks the cursor. In creative mode only the client knows what it holds, also without any mod.
     *
     * @param count the number
     * @param item the item
     */
    @Then("the cursor holds {int} {item}")
    fun cursorHolds(count: Int, item: Item) = checkCursor("$count ${item.name}")

    /**
     * Checks that the cursor is empty.
     */
    @Then("the cursor holds nothing")
    fun cursorHoldsNothing() = checkCursor(NOTHING)

    /**
     * Checks the cursor on both sides, and in creative mode only on the client.
     *
     * @param expected the right stack
     */
    private fun checkCursor(expected: String) {
        val client = session.client()
        if (!client.creative) {
            checkBothSides("The cursor", "hold", expected, client.cursor, session.server().cursor)
        } else if (client.cursor != expected) {
            throw CheckFailure("The cursor must hold $expected. The player sees ${client.cursor}.")
        }
    }

    /**
     * Checks how many of an item the inventory has.
     *
     * @param count the number
     * @param item the item
     */
    @Then("the inventory has {int} {item}")
    fun inventoryHas(count: Int, item: Item) =
        checkBothSides("The inventory", "have", "$count ${item.name}", "${session.client().inventory[item.name] ?: 0} ${item.name}", "${session.server().inventory[item.name] ?: 0} ${item.name}")

    /**
     * Checks that the inventory is empty.
     */
    @Then("the inventory is empty")
    fun inventoryIsEmpty() = checkBothSides("The inventory", "have", NOTHING, session.client().inventory.describe(), session.server().inventory.describe())

    /**
     * Checks that the chat has a message.
     *
     * @param message the whole message
     */
    @Then("the chat says {string}")
    fun chatSays(message: String) {
        session.awaitClient("the message '$message'", { "The chat says ${it.chat}" }) { message in it.chat }
    }

    /**
     * Writes the items of an inventory.
     *
     * @return the counts and names, or [NOTHING]
     */
    private fun Map<String, Int>.describe(): String = if (isEmpty()) NOTHING else entries.joinToString(", ") { "${it.value} ${it.key}" }

    private companion object {
        const val INVENTORY = "Open/Close Inventory"
    }
}
