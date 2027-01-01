package maestro.flowexecutor.maestro2

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.FlowEvent
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepStarted
import org.slf4j.LoggerFactory

/**
 * Gives each event to every listener, in the order of the list, and waits for each call to finish before
 * the next.
 *
 * A listener that throws is logged and nothing else changes: the listeners after it still get the event,
 * and the execution goes on. A `CancellationException` thrown by a listener is treated the same way. It does
 * not cancel the execution, because only the caller's cancel of `execute` does that.
 *
 * Every call is made where a cancel cannot interrupt it. A listener that suspends, as one that writes to a
 * file or a socket does, would otherwise be cancelled before it did anything once the caller has cancelled,
 * and the events that report the cancel would be lost.
 */
internal class EventSender(private val listeners: List<FlowListener>) {

    /** Sends [event] from a coroutine. */
    suspend fun send(event: FlowEvent) = withContext(NonCancellable) {
        for (listener in listeners) {
            @Suppress("TooGenericExceptionCaught") // Whatever a listener throws, an Error included, is logged and changes nothing.
            try {
                deliver(listener, event)
            } catch (thrown: Throwable) {
                logThrown(event, thrown)
            }
        }
    }

    /**
     * Sends [event] from one of `Orchestra`'s callbacks, which are not `suspend`, and returns when every
     * listener has finished with it.
     *
     * The listeners are called on the thread the callback is on, which is the thread the execution's coroutine
     * is running on at that moment, each call in a `runBlocking` of its own. `Orchestra` executes nothing while
     * a callback has not returned, so blocking there is what "each call finishes before the executor moves on"
     * means. `Orchestra`'s own artifact listener waits for the device the same way. The `runBlocking` is not a
     * child of the execution's coroutine, so a listener that suspends still runs to its end after a cancel.
     *
     * **A caller inside `runBlocking`.** When the caller runs `execute` in a `runBlocking`, a `runBlocking`
     * started on that thread shares its event loop. So a listener may wait for another coroutine of the
     * caller's `runBlocking`, such as one that reads the channel the listener sends to, or switch to the
     * caller's context.
     *
     * **A caller on another single-threaded dispatcher.** There the thread is blocked here and cannot run
     * anything else that dispatcher is given. A listener that switches to that dispatcher, or waits for a
     * coroutine on it, waits for the thread it is blocking, and the execution never ends. The same holds for a
     * dispatcher limited to one thread at a time.
     *
     * **Interrupts.** `runBlocking` throws before it runs anything when its thread is already interrupted. So
     * the thread's interrupt flag is taken down before the listeners are called and put back afterwards: an
     * interrupt that came before the event drops nothing, and whoever set the flag still finds it set. An
     * interrupt that arrives while a listener is suspended cuts that one call short. It is logged like a
     * listener that threw, the listeners after it still get the event, and the flag is put back at the end.
     */
    fun sendBlocking(event: FlowEvent) {
        var interrupted = Thread.interrupted()
        for (listener in listeners) {
            @Suppress("TooGenericExceptionCaught") // Whatever a listener throws, an Error included, is logged and changes nothing.
            try {
                runBlocking { deliver(listener, event) }
            } catch (thrown: Throwable) {
                // runBlocking takes the flag down itself when an interrupt ends it, and throws this.
                if (thrown is InterruptedException) interrupted = true
                logThrown(event, thrown)
            } finally {
                // A flag that is still up must not stop the next call before it starts.
                if (Thread.interrupted()) interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private fun logThrown(event: FlowEvent, thrown: Throwable) {
        logger.warn("A flow listener threw on {} for flow {}. The execution goes on.", event::class.simpleName, event.flowId, thrown)
    }

    private suspend fun deliver(listener: FlowListener, event: FlowEvent) = when (event) {
        is FlowStarted -> listener.onFlowStarted(event)
        is StepStarted -> listener.onStepStarted(event)
        is StepFinished -> listener.onStepFinished(event)
        is ArtifactWritten -> listener.onArtifactWritten(event)
        is FlowFinished -> listener.onFlowFinished(event)
    }

    private companion object {
        val logger = LoggerFactory.getLogger(EventSender::class.java)
    }
}
