@file:Suppress("NOTHING_TO_INLINE")

package example.synced

import de.waterdu.atlantis.network.Synced

/**
 * Declares a synced value through a function that is not inline, so that the name is a parameter.
 */
object KotlinHelper {

    /**
     * Declares the value.
     *
     * @param name the name of the value
     */
    fun declare(name: String) {
        Synced.global(name, Int::class.javaObjectType, 0)
    }
}

/**
 * Calls an inline function with a name that is not a constant.
 */
object KotlinInlineCall {

    /**
     * Declares the value.
     *
     * @param number a part of the name
     */
    fun declare(number: Int) {
        KotlinDeclarations.inlined("value_$number", 0)
    }
}

/**
 * Has a method that is not inline and that calls an inline function of the same name with a name that is a parameter.
 */
object KotlinSameName {

    /**
     * Declares the value.
     *
     * @param name the name of the value
     */
    fun declare(name: String) {
        declare(name, 0)
    }

    /**
     * Declares the value of the caller.
     *
     * @param name the name of the value
     * @param value the default value
     * @return the value
     */
    inline fun declare(name: String, value: Int): Synced.Global<Int> = Synced.global(name, Int::class.javaObjectType, value)
}

/**
 * Calls an inline function that has a constant name with two types.
 */
object KotlinTwoTypes {

    /**
     * Declares the values.
     */
    fun declare() {
        typed(0)
        typed("")
    }

    /**
     * Declares a value with the type of the caller.
     *
     * @param value the default value
     * @return the value
     */
    inline fun <reified T : Any> typed(value: T): Synced.Global<T> = Synced.global("typed", T::class.javaObjectType, value)
}
