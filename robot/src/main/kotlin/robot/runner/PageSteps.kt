package robot.runner

import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import robot.CheckFailure
import robot.GameSession.Companion.STEP_SECONDS

/**
 * What a player does with a page of an addon. The page of the test addon has a diamond that buys one for a single click, a
 * paper that counts each click, and an emerald that wants a confirmation.
 */
class PageSteps {

    private val session = Stage.session
    private var places = emptyList<String>()
    private var quickClicks = 0

    /**
     * Opens the page of the test addon with a command that the player types. Before that, it waits until the client is fast
     * enough for the clicks of a page: after the start, it draws only some frames each second.
     */
    @When("the player opens the test page")
    fun opensPage() {
        session.awaitClient("a client with $FRAMES frames per second", { "It draws ${it.framesPerSecond}" }, SPEED_SECONDS) { it.framesPerSecond >= FRAMES }
        session.robot("press", "control" to "Open Chat")
        session.awaitClient("the chat", { "The screen is '${it.screen}'" }) { it.screen == "ChatScreen" }
        session.robot("type", "text" to "/robot page")
        session.robot("press", "key" to ENTER)
        session.awaitClient("the test page", { "The page has ${it.buttons}" }) { it.buttons.size == BUTTONS }
        session.settle()
        places = session.client().places
    }

    /**
     * Clicks a button once, and waits for the answer of the server.
     *
     * @param button the item of the button
     */
    @When("the player clicks the {item}")
    fun clicks(button: Item) = clicks(button, 1)

    /**
     * Clicks a button and waits for the answer of the server after each click. Until then, the client shows the item on the
     * cursor and not in its slot.
     *
     * @param button the item of the button
     * @param times the number of clicks
     */
    @When("the player clicks the {item} {int} times")
    fun clicks(button: Item, times: Int) {
        repeat(times) {
            clicksAtOnce(button, 1)
        }
    }

    /**
     * Clicks a button again and again without a wait, always at the same place.
     *
     * @param button the item of the button
     * @param times the number of clicks
     */
    @When("the player quickly clicks the {item} {int} times")
    fun clicksAtOnce(button: Item, times: Int) {
        quickClicks = times
        session.click("item", button.name, times)
    }

    /**
     * Clicks a button two times without a wait, on a page that just opened. It counts only if the page took both clicks, and so
     * quickly that they are a double click. Else the robot was too slow, or the second click came while the page showed itself
     * again. Then the player opens the page again and tries it again.
     *
     * @param button the item of the button
     * @throws CheckFailure if the page took more clicks than two, or if no try was a double click
     */
    @When("the player double-clicks the {item}")
    fun doubleClicks(button: Item) {
        var taken = ""
        for (tries in 1..DOUBLE_CLICK_TRIES) {
            if (tries > 1) {
                session.robot("press", "key" to ESCAPE)
                opensPage()
            }

            val before = session.server().clicks.size
            clicksAtOnce(button, 2)
            val clicks = session.server().clicks.drop(before)
            if (clicks.size > 2) {
                throw CheckFailure("The robot clicked 2 times, and the page took ${clicks.size} clicks.")
            }

            val millis = if (clicks.size == 2) clicks[1].millis - clicks[0].millis else null
            if (millis != null && millis <= DOUBLE_CLICK_MILLIS) {
                return
            }

            taken = if (millis == null) "${clicks.size} of 2 clicks" else "2 clicks, $millis ms apart"
        }
        throw CheckFailure("The robot cannot double-click the ${button.name}. The page took $taken. A double click has 2 clicks in $DOUBLE_CLICK_MILLIS ms.")
    }

    /**
     * Clicks a button one second after the last click. The time is a part of the rule that the scenario checks: a click
     * that comes too early or too late does not confirm.
     *
     * @param button the item of the button
     * @throws CheckFailure if the robot was too slow for the rule
     */
    @When("the player clicks the {item} again a second later")
    fun clicksLater(button: Item) {
        session.settle(SECOND)
        clicks(button)

        val (first, second) = session.server().clicks.takeLast(2).map { it.millis }
        if (second - first > CONFIRM_MILLIS) {
            throw CheckFailure("The robot was too slow. Its clicks are ${second - first} ms apart, and the button waits only $CONFIRM_MILLIS ms.")
        }
    }

    /**
     * Clicks a button while Shift is down.
     *
     * @param button the item of the button
     */
    @When("the player shift-clicks the {item}")
    fun shiftClicks(button: Item) {
        session.robot("hold", "key" to SHIFT)
        clicks(button)
        session.robot("release", "key" to SHIFT)
    }

    /**
     * Presses a number key while the pointer is on a button.
     *
     * @param number the number
     * @param button the item of the button
     */
    @When("the player presses {int} over the {item}")
    fun pressesNumber(number: Int, button: Item) {
        session.awaitShown("item", button.name)
        session.robot("hover", "thing" to "item", "of" to button.name)
        session.robot("press", "control" to "Hotbar Slot $number")
        session.settle()
    }

    /**
     * Checks that the server got the last click, so that a scenario in which nothing changes proves something.
     *
     * @param kind how the player clicked: `shift-click` or `number key`
     * @param button the item of the button
     */
    @Then("the page got the {word} on the {item}")
    fun gotClick(kind: String, button: Item) = checkGot(kind, button)

    /**
     * Checks that the server got the last press of a number key.
     *
     * @param button the item of the button
     */
    @Then("the page got the number key on the {item}")
    fun gotNumberKey(button: Item) = checkGot("number key", button)

    /**
     * Checks what the server got last.
     *
     * @param kind how the player clicked
     * @param button the item of the button
     */
    private fun checkGot(kind: String, button: Item) {
        val got = session.server().clicks.lastOrNull()?.let { "a ${it.kind} on the ${it.button}" } ?: "nothing"
        if (got != "a $kind on the ${button.name}") {
            throw CheckFailure("The page must get a $kind on the ${button.name}. It got $got.")
        }
    }

    /**
     * Checks that the counting button counted each click that the page took. A page takes no click while the last one still runs,
     * so the number of very quick clicks that it takes can differ. It never takes more clicks than the robot made.
     *
     * @param button the item of the button
     */
    @Then("the {item} counted each click that the page took")
    fun countedEachClick(button: Item) {
        val read = { session.client().buttons[button.name].orEmpty() to session.server().clicks.count { it.button == button.name } }
        session.await("a count of each click", STEP_SECONDS, read, { (text, taken) -> taken in MANY..quickClicks && text == "Clicks: $taken" }, { (text, taken) -> "The robot clicked $quickClicks times, the page took $taken clicks, and the ${button.name} says '$text'" })
    }

    /**
     * Checks that each button of the page is where it was when the page opened, and nowhere else.
     */
    @Then("each button is still in its place")
    fun buttonsInPlace() {
        val now = session.client().places
        if (now != places) {
            throw CheckFailure("The page must have ${places.joinToString(" and ")}. The player sees ${now.joinToString(" and ")}.")
        }
    }

    /**
     * Checks what a button says.
     *
     * @param button the item of the button
     * @param text the whole name
     */
    @Then("the {item} says {string}")
    fun says(button: Item, text: String) {
        session.awaitClient("'$text' on the ${button.name}", { "The page has ${it.buttons}" }) { it.buttons[button.name] == text }
    }

    /**
     * Waits until a button says something again that it said before.
     *
     * @param seconds the time after which it changes back
     * @param button the item of the button
     * @param text the whole name
     */
    @Then("{int} seconds later the {item} says {string} again")
    fun saysAgain(seconds: Int, button: Item, text: String) {
        session.settle(seconds * SECOND)
        says(button, text)
    }

    private companion object {
        const val ESCAPE = 256
        const val ENTER = 257
        const val SHIFT = 340
        const val BUTTONS = 3
        const val MANY = 2
        const val SECOND = 1_000L
        const val FRAMES = 10
        const val SPEED_SECONDS = 180L
        const val DOUBLE_CLICK_TRIES = 5
        const val DOUBLE_CLICK_MILLIS = 250
        const val CONFIRM_MILLIS = 3_000
    }
}
