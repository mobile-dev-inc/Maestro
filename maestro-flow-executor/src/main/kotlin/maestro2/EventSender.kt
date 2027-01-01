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
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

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
     * It blocks the thread the callback is on, which is the thread the execution's coroutine is running on
     * at that moment. `Orchestra` executes nothing while a callback has not returned, so blocking there is
     * what "each call finishes before the executor moves on" means. `Orchestra`'s own artifact listener waits
     * for the device the same way.
     *
     * The listeners are called on a thread of their own, each call in a `runBlocking` there. That coroutine
     * is not a child of the execution's, so a listener that suspends still runs to its end after a cancel.
     *
     * An interrupt drops no event. `runBlocking` gives up as soon as its thread is interrupted, and throws
     * before it runs anything when the thread already was. So the listeners do not run on the thread that
     * blocks here, which someone may interrupt to stop a call to the device. This thread waits for them
     * through interrupts and keeps its interrupt flag for whoever set it. A listener that interrupts the
     * thread it runs on ends only its own call: the flag is taken down before the next listener is called.
     *
     * The cost is that a listener must not wait for the thread that is blocked here. A caller that executes
     * on a single-threaded dispatcher and has a listener that switches to that same dispatcher would wait
     * for itself.
     */
    fun sendBlocking(event: FlowEvent) {
        val delivery = listenerThreads.submit { listeners.forEach { deliverBlocking(it, event) } }
        var interrupted = false
        var finished = false
        while (!finished) {
            try {
                delivery.get()
                finished = true
            } catch (expectedWhileWaiting: InterruptedException) {
                // Someone interrupted this thread while a listener was at work. The listeners still finish.
                interrupted = true
            } catch (failed: ExecutionException) {
                // deliverBlocking catches what a listener throws, so this is not expected. It is still not the flow's failure.
                logThrown(event, failed.cause ?: failed)
                finished = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    /** Calls one listener on the current thread and waits for it. */
    private fun deliverBlocking(listener: FlowListener, event: FlowEvent) {
        @Suppress("TooGenericExceptionCaught") // Whatever a listener throws, an Error included, is logged and changes nothing.
        try {
            runBlocking { deliver(listener, event) }
        } catch (thrown: Throwable) {
            logThrown(event, thrown)
        } finally {
            // A listener may have interrupted this thread. The next call starts without the flag.
            Thread.interrupted()
        }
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

        /**
         * The threads listeners are called on from a callback. Shared by every execution: a thread is made
         * when one is needed and goes away when it has been idle for a minute, and none keeps the JVM alive.
         */
        val listenerThreads: ExecutorService = Executors.newCachedThreadPool { task ->
            Thread(task, "maestro-flow-listener").apply { isDaemon = true }
        }
    }
}
