package joincheck

import groovy.json.JsonSlurper
import java.io.File

/** The state of a verdict. */
enum class State {
    RUNNING,
    PASS,
    FAIL,
}

/**
 * The result of one step of a check.
 *
 * @property name the name of the step
 * @property pass whether the step passed
 * @property millis the time from the start of the side to the result
 * @property detail what the step found
 */
data class Step(val name: String, val pass: Boolean, val millis: Long, val detail: String)

/**
 * The verdict that one side of a cell writes.
 *
 * @property side `server` or `client`
 * @property state the state of the check
 * @property waiting the step that the side waits for, or `null`
 * @property steps the results so far
 */
data class Verdict(val side: String, val state: State, val waiting: String?, val steps: List<Step>)

/**
 * Reads a verdict file.
 *
 * @param file the verdict file
 * @return the verdict, or `null` if the file is missing, half written or not a verdict
 */
fun readVerdict(file: File): Verdict? {
    if (!file.isFile) {
        return null
    }

    return try {
        val root = JsonSlurper().parseText(file.readText()) as? Map<*, *> ?: return null
        val side = root["side"] as? String ?: return null
        val state = State.valueOf((root["state"] as? String ?: return null).uppercase())
        val waiting = root["waiting"] as? String
        val steps = (root["steps"] as? List<*> ?: emptyList<Any>()).map { entry ->
            val step = entry as Map<*, *>
            Step(
                step["name"] as String,
                step["pass"] as Boolean,
                (step["millis"] as Number).toLong(),
                step["detail"]?.toString().orEmpty(),
            )
        }
        Verdict(side, state, waiting, steps)
    } catch (_: Exception) {
        null
    }
}
