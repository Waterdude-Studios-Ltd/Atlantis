package de.waterdu.atlantis.network.internal

import de.waterdu.atlantis.network.Synced

/**
 * Declares synced values as an addon in Kotlin does, for the scan of its bytecode.
 */
object KotlinPoints {

    private const val POINTS = "points"

    private lateinit var points: Synced.PerPlayer<Int>

    private var motd: Synced.Global<String>? = null

    /**
     * Declares a per-player value with a constant name and a boxed type, and a global value through local variables.
     */
    @JvmStatic
    fun declare() {
        points = Synced.perPlayer("kotlin", POINTS, Int::class.javaObjectType, 0)
        val name = "motd"
        val type = String::class.java
        motd = Synced.global("kotlin", name, type, "")
    }
}
