package maestro.flowexecutor.maestro3.executor

import maestro.flowexecutor.maestro3.interpreter.Clock
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The executor's own log of one execution, kept in memory until it is written as the Maestro log.
 *
 * @param clock the time each line is stamped with.
 */
internal class ExecutionLog(private val clock: Clock) {
    private val lines = CopyOnWriteArrayList<String>()

    /** Adds one line, with the time. */
    fun line(text: String) {
        lines += "${clock.now()} $text"
    }

    /** Every line so far, each ended by a line break. */
    fun text(): String = lines.joinToString("") { "$it\n" }
}
