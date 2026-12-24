package robot

import com.google.gson.JsonObject

/**
 * What one side knows of the player: the client, so what the player sees, or the server. Items and Pokémon have the names
 * that a player reads.
 *
 * @property json the description that the robot addon wrote
 */
class Sight(val json: JsonObject) {

    /** The item on the cursor with its count, or [NOTHING]. */
    val cursor: String
        get() = text("cursor")

    /** The item in the main hand, or [NOTHING]. Only the client has it. */
    val hand: String
        get() = text("hand")

    /** `true` in creative mode. */
    val creative: Boolean
        get() = json["creative"]?.asBoolean ?: false

    /** The items of the inventory with their counts. */
    val inventory: Map<String, Int>
        get() = json.getAsJsonObject("inventory")?.entrySet()?.associate { it.key to it.value.asInt }.orEmpty()

    /** The names of the Pokémon in the party. */
    val party: List<String>
        get() = names("party")

    /** The names of the Pokémon in the PC. The client knows them only while the PC is open. */
    val pc: List<String>
        get() = names("pc")

    /** What the test addon was told by events. Only the server has it. */
    val told: List<String>
        get() = texts("told")

    /** The clicks that pages of addons took, the oldest first. Only the server has it. */
    val clicks: List<PageClick>
        get() = json.getAsJsonArray("clicks")?.map { it.asJsonObject }.orEmpty().map { PageClick(it["kind"].asString, it["button"].asString, it["millis"].asLong) }

    /** How many frames the client drew in the last second. Only the client has it. */
    val framesPerSecond: Int
        get() = json["frames per second"]?.asInt ?: 0

    /** The messages in the chat, the newest first. Only the client has it. */
    val chat: List<String>
        get() = texts("chat")

    /** The buttons of the open page: the name that each one shows, by its item. Only the client has it. */
    val buttons: Map<String, String>
        get() = json.getAsJsonObject("buttons")?.entrySet()?.associate { it.key to it.value.asString }.orEmpty()

    /** The items of the open page with their slots. Only the client has it. */
    val places: List<String>
        get() = texts("places")

    /** The class name of the open screen, or an empty text. Only the client has it. */
    val screen: String
        get() = text("screen")

    /** The mode of the open PC, or an empty text. Only the client has it. */
    val mode: String
        get() = text("mode")

    /** The open screen of an evolution: `running`, `over`, or an empty text without one. Only the client has it. */
    val evolution: String
        get() = text("evolution")

    /** `true` while the client shows its loading screen. */
    val loading: Boolean
        get() = json["loading"]?.asBoolean ?: false

    /** `true` when the player is in a world. */
    val inWorld: Boolean
        get() = json["inWorld"]?.asBoolean ?: false

    /** Why the client lost its connection, or an empty text. */
    val disconnected: String
        get() = text("disconnected")

    /**
     * Gets what a Pokémon of the player holds.
     *
     * @param pokemon the name of the Pokémon
     * @return the item, [NOTHING], or `null` if this side does not know the Pokémon
     */
    fun heldBy(pokemon: String): String? = (entries("party") + entries("pc")).firstOrNull { it["name"].asString == pokemon }?.get("holds")?.asString

    /**
     * Gets the names of the Pokémon in a storage.
     *
     * @param storage the storage
     * @return the names
     */
    private fun names(storage: String): List<String> = entries(storage).map { it["name"].asString }

    /**
     * Gets the entries of a storage.
     *
     * @param storage the storage
     * @return the entries
     */
    private fun entries(storage: String): List<JsonObject> = json.getAsJsonArray(storage)?.map { it.asJsonObject }.orEmpty()

    /**
     * Gets a list of texts.
     *
     * @param name the name of the list
     * @return the texts
     */
    private fun texts(name: String): List<String> = json.getAsJsonArray(name)?.map { it.asString }.orEmpty()

    /**
     * Gets a text.
     *
     * @param name the name of the text
     * @return the text, or an empty one
     */
    private fun text(name: String): String = json[name]?.asString.orEmpty()

    companion object {

        /** The text for no item. */
        const val NOTHING = "nothing"
    }
}

/**
 * Checks that the player sees the right thing, and that the server has it too.
 *
 * @param who who has it, at the start of a sentence, such as `The cursor`
 * @param verb what they do with it, such as `hold`
 * @param expected the right thing
 * @param seen what the client shows
 * @param real what the server has
 * @throws CheckFailure if one of them is wrong
 */
fun checkBothSides(who: String, verb: String, expected: String, seen: String, real: String) {
    if (seen != expected || real != expected) {
        throw CheckFailure("$who must $verb $expected. The player sees $seen, and the server has $real.")
    }
}

/**
 * A click that a page of an addon took.
 *
 * @property kind how the player clicked, such as `shift-click`
 * @property button the item of the button
 * @property millis the time at which the server got it
 */
data class PageClick(val kind: String, val button: String, val millis: Long)
