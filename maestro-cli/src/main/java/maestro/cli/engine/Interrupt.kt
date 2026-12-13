package maestro.cli.engine

import sun.misc.Signal
import sun.misc.SignalHandler
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Does [work] that has engines running flows, which [close] shuts down, and returns what it returns.
 *
 * An interrupt ends this process as it ends one that does not handle it, once the engines have closed their
 * devices: a shell then stops the loop it runs maestro in. However this process comes to end, the engines go
 * away under the work, which is no failure of it: what the work then throws is not said, and the process ends
 * with nothing more to say.
 *
 * [work] is given a way to ask whether this process is ending.
 */
internal fun <T> withEngines(close: () -> Unit, work: (leaving: () -> Boolean) -> T): T {
    val leaving = AtomicBoolean()
    Runtime.getRuntime().addShutdownHook(Thread({ leaving.set(true) }, "leaving"))
    if (!System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
        dieOfInterrupt(after = {
            leaving.set(true)
            close()
        })
    }

    try {
        return work(leaving::get)
    } catch (e: Throwable) {
        while (leaving.get()) Thread.sleep(Long.MAX_VALUE)
        throw e
    } finally {
        close()
    }
}

/**
 * Has an interrupt, which is what a Ctrl-C sends, end this process as it ends a program that does not handle
 * it: killed by the signal, once [after] has run. It is for a command that has engines running, which [after]
 * gives the time to shut down.
 *
 * Left to the JVM, the process would exit with a status of its own. A shell takes that for a program that
 * dealt with the interrupt itself, and carries on: with the next round of a loop, where the user meant to
 * stop the loop.
 *
 * Not for Windows, where what stops a console process is a console event, and no signal.
 */
internal fun dieOfInterrupt(after: () -> Unit) {
    // A JVM that was told to leave signals alone (-Xrs) refuses the handler. It then ends as JVMs do.
    runCatching {
        Signal.handle(Signal("INT")) { interrupt ->
            after()
            // Now without a handler, the interrupt is sent again. The JVM only raises signals it handles.
            Signal.handle(interrupt, SignalHandler.SIG_DFL)
            ProcessBuilder("kill", "-INT", ProcessHandle.current().pid().toString()).start().waitFor()
            // Not reached, unless there was no sending it. Then the exit is the one the JVM would have made.
            Runtime.getRuntime().halt(128 + interrupt.number)
        }
    }
}
