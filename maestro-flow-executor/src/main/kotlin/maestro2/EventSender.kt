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
            @Suppress("TooGenericExceptionCaught") // Whatever a listener throws is logged and changes nothing.
            try {
                deliver(listener, event)
            } catch (thrown: Throwable) {
                logger.warn("A flow listener threw on {} for flow {}. The execution goes on.", event::class.simpleName, event.flowId, thrown)
            }
        }
    }

    /**
     * Sends [event] from one of `Orchestra`'s callbacks, which are not `suspend`, and returns when every
     * listener has finished with it.
     *
     * It blocks the thread the callback is on, which is the thread the execution's coroutine is running on
     * at that moment. `Orchestra` executes nothing while a callback has not returned, so blocking there is
     * what "each call finishes before the executor moves on" means. `runBlocking` starts a coroutine of its
     * own, not a child of the execution's, so a listener that suspends still runs to its end after a cancel.
     * `Orchestra`'s own artifact listener waits for the device the same way.
     *
     * The cost is that a listener must not wait for the thread that is blocked here. A caller that executes
     * on a single-threaded dispatcher and has a listener that switches to that same dispatcher would wait
     * for itself.
     */
    fun sendBlocking(event: FlowEvent) {
        try {
            runBlocking { send(event) }
        } catch (interrupted: InterruptedException) {
            // The thread was interrupted while a listener was at work. Keep the flag for whoever set it.
            Thread.currentThread().interrupt()
            logger.warn("Interrupted while a flow listener handled {} for flow {}", event::class.simpleName, event.flowId, interrupted)
        }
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
