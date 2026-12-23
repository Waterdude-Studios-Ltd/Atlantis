@file:Suppress("NOTHING_TO_INLINE")

package example.synced

import de.waterdu.atlantis.network.Synced

/**
 * Declares synced values in the ways that Atlantis can read in Kotlin code: `const`, `val` and class literals, and
 * inline functions, whose own code Atlantis cannot read but which kotlinc copies to each call.
 */
object KotlinDeclarations {

    private const val POINTS = "points"

    lateinit var points: Synced.PerPlayer<Int>

    lateinit var season: Synced.Global<String>

    /**
     * Declares the values.
     */
    fun declare() {
        points = Synced.perPlayer(POINTS, Int::class.javaObjectType, 0)
        val name = "season"
        val type = String::class.java
        season = Synced.global(name, type, "none")
        inlined("inlined", 1)
        inlinedByDefault()
        reified("reified", "text")
        reifiedName("text")
        reifiedBox("reified_box", 1)
        reifiedNameBox(1)
        inlinedWithOverloads("overloads")
        inlinedInModule("in_module")
        inlinedWithJvmName("jvm_name")
        inlinedPrivately("private")
        name("top_level")
        listOf(1).forEach { Synced.global("in_lambda", Int::class.javaObjectType, it) }
        runCatching { Synced.global("in_try", String::class.java, "") }
    }

    /**
     * Declares a value with the name of the caller.
     *
     * @param name the name of the value
     * @param value the default value
     * @return the value
     */
    inline fun inlined(name: String, value: Int): Synced.Global<Int> = Synced.global(name, Int::class.javaObjectType, value)

    /**
     * Declares a value with a name that the caller can leave out.
     *
     * @param name the name of the value
     * @return the value
     */
    inline fun inlinedByDefault(name: String = "by_default"): Synced.Global<Int> = Synced.global(name, Int::class.javaObjectType, 0)

    /**
     * Declares a value with the name and the type of the caller.
     *
     * @param name the name of the value
     * @param value the default value
     * @return the value
     */
    inline fun <reified T : Any> reified(name: String, value: T): Synced.Global<T> = Synced.global(name, T::class.java, value)

    /**
     * Declares a value with a constant name and the type of the caller.
     *
     * @param value the default value
     * @return the value
     */
    inline fun <reified T : Any> reifiedName(value: T): Synced.PerPlayer<T> = Synced.perPlayer("reified_name", T::class.java, value)

    /**
     * Declares a value with the name and the type of the caller, through `javaObjectType`.
     *
     * @param name the name of the value
     * @param value the default value
     * @return the value
     */
    inline fun <reified T : Any> reifiedBox(name: String, value: T): Synced.Global<T> = Synced.global(name, T::class.javaObjectType, value)

    /**
     * Declares a value with a constant name and the type of the caller, through `javaObjectType`.
     *
     * @param value the default value
     * @return the value
     */
    inline fun <reified T : Any> reifiedNameBox(value: T): Synced.PerPlayer<T> = Synced.perPlayer("reified_name_box", T::class.javaObjectType, value)

    /**
     * Declares a value with a constant name and the type of the caller. Nothing calls it, so it declares nothing.
     *
     * @param value the default value
     * @return the value
     */
    inline fun <reified T : Any> reifiedWithoutCall(value: T): Synced.Global<T> = Synced.global("reified_without_call", T::class.javaObjectType, value)

    /**
     * Declares a value from a function that can suspend.
     */
    suspend fun declareLater() {
        inlinedSuspend("suspend")
    }

    /**
     * Declares a value with the name of the caller. kotlinc writes this code a second time, as `inlinedSuspend$$forInline`.
     *
     * @param name the name of the value
     * @return the value
     */
    suspend inline fun inlinedSuspend(name: String): Synced.Global<Int> = Synced.global(name, Int::class.javaObjectType, 0)

    /**
     * Declares a value with the name of the caller. kotlinc 2.4 copies this code to the overloads for Java.
     *
     * @param name the name of the value
     * @param value the default value
     * @return the value
     */
    @JvmOverloads
    inline fun inlinedWithOverloads(name: String = "overloads", value: Int = 0): Synced.Global<Int> = Synced.global(name, Int::class.javaObjectType, value)

    /**
     * Declares a value with the name of the caller. The name of the method in the bytecode has the name of the module.
     *
     * @param name the name of the value
     * @return the value
     */
    internal inline fun inlinedInModule(name: String = "module"): Synced.Global<Int> = Synced.global(name, Int::class.javaObjectType, 0)

    /**
     * Declares a value with the name of the caller. The method has another name in the bytecode.
     *
     * @param name the name of the value
     * @return the value
     */
    @JvmName("renamed")
    inline fun inlinedWithJvmName(name: String): Synced.Global<Int> = Synced.global(name, Int::class.javaObjectType, 0)

    /**
     * Declares a value with the name of the caller.
     *
     * @param name the name of the value
     * @return the value
     */
    private inline fun inlinedPrivately(name: String): Synced.Global<Int> = Synced.global(name, Int::class.javaObjectType, 0)
}

/**
 * Declares a value with the name of the caller, at the top level of a file.
 *
 * @param name the name of the value
 * @return the value
 */
inline fun name(name: String): Synced.Global<Int> = Synced.global(name, Int::class.javaObjectType, 0)
