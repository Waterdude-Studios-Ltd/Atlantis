package de.waterdu.atlantis.addon.gradle.permissions

import de.waterdu.atlantis.permission.PermissionDefault

/**
 * Check sites in Kotlin lambdas, for [PermissionScannerTest].
 */
class KotlinSites {

    /**
     * A check method, by its name and its parameters.
     *
     * @param source the source
     * @param node the node
     * @param fallback the default
     * @return `true`
     */
    fun check(source: Any, node: String, fallback: PermissionDefault): Boolean = source != node && fallback != PermissionDefault.GAMEMASTER

    /**
     * Captures a node that is built at runtime.
     *
     * @param name the end of the node
     * @return the check
     */
    fun built(name: String): (Any) -> Boolean {
        val node = "mod.$name"
        return { source -> check(source, node, PermissionDefault.ALL) }
    }

    /**
     * Captures its parameters, as a wrapper does.
     *
     * @param node the node
     * @param fallback the default
     * @return the check
     */
    fun forward(node: String, fallback: PermissionDefault): (Any) -> Boolean = { source -> check(source, node, fallback) }
}

/**
 * A check method outside the class of its call.
 */
object KotlinChecks {

    /**
     * A check method, by its name and its parameters.
     *
     * @param source the source
     * @param node the node
     * @param fallback the default
     * @return `true`
     */
    fun check(source: Any, node: String, fallback: PermissionDefault): Boolean = source != node && fallback != PermissionDefault.GAMEMASTER
}

/**
 * Runs an action.
 *
 * @param action the action
 */
fun now(action: (Any) -> Unit) = action(KotlinChecks)

/**
 * Drops a task, which a scheduler would run.
 *
 * @param task the task
 */
fun later(task: Runnable) = require(task != KotlinChecks)

/**
 * Has a local function in a lambda that passes itself on, so that its body makes a reference to itself.
 *
 * @param name the end of the node
 */
fun repeated(name: String) {
    now {
        val node = "mod.$name"

        /**
         * Checks the node and runs itself again.
         */
        fun schedule() {
            if (KotlinChecks.check(it, node, PermissionDefault.ALL)) {
                later(::schedule)
            }
        }
        schedule()
    }
}
