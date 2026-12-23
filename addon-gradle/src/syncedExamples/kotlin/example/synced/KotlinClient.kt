package example.synced

import de.waterdu.atlantis.network.Synced
import net.minecraft.server.level.ServerPlayer

/**
 * Reads synced values with `local()`, and calls `get` of a map.
 */
object KotlinLocal {

    /**
     * Reads the values.
     *
     * @param names a map that is no synced value
     * @return the values
     */
    fun read(names: Map<String, String>): String = KotlinDeclarations.season.local() + KotlinDeclarations.points.local() + names["a"]
}

/**
 * Reads a global value with `get()`.
 */
object KotlinGet {

    /**
     * Reads the value.
     *
     * @return the value
     */
    fun read(): String = KotlinDeclarations.season.get()
}

/**
 * Reads a per-player value in a lambda that is not inline.
 */
object KotlinLambda {

    /**
     * Reads the value.
     *
     * @return a function that reads the value
     */
    fun read(): (ServerPlayer) -> Int = { player -> KotlinDeclarations.points.get(player) }
}

/**
 * Reads through a method reference.
 */
object KotlinReference {

    /**
     * Reads the value.
     *
     * @param value the synced value
     * @return a function that reads the value
     */
    fun read(value: Synced.Global<String>): () -> String = value::get
}

/**
 * Sets a value.
 */
object KotlinSet {

    /**
     * Sets the value.
     */
    fun write() {
        KotlinDeclarations.season.set("winter")
    }
}
