package maestro.flowexecutor.maestro2

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import maestro.flowexecutor.contract.FlowEvent
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import org.junit.jupiter.api.Test
import java.nio.file.Paths
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Which thread the listeners are called on, and that no event is dropped: not when that thread is interrupted,
 * and not when a listener throws anything at all.
 */
class EventSenderTest {

    /** Suspends before it records, as a listener that writes to a file or a socket would. */
    private class Recorder : FlowListener {
        val events = CopyOnWriteArrayList<FlowEvent>()
        override suspend fun onFlowStarted(event: FlowStarted) = record(event)
        override suspend fun onStepStarted(event: StepStarted) = record(event)
        override suspend fun onStepFinished(event: StepFinished) = record(event)
        private suspend fun record(event: FlowEvent) {
            yield()
            events += event
        }
    }

    private val flowStarted = FlowStarted("flow.yaml", "flow", emptyList(), null, Instant.now())
    private val stepStarted =
        StepStarted("flow.yaml", 0, null, "/commands/0", "back", "Back", Paths.get("flow.yaml"), 3, Instant.now())
    private val stepFinished = StepFinished("flow.yaml", 0, StepOutcome.Passed, null, emptyList(), Instant.now())
    private val events = listOf(flowStarted, stepStarted, stepFinished)

    /** Runs [block] on a thread of its own, so an interrupt flag set here is not left on a test worker's thread. */
    private fun <T> onOwnThread(block: () -> T): T {
        var result: Result<T>? = null
        thread { result = runCatching(block) }.join()
        return checkNotNull(result).getOrThrow()
    }

    @Test
    fun `a thread that is already interrupted still delivers every event, and is still interrupted afterwards`() {
        val recorder = Recorder()
        val sender = EventSender(listOf(recorder))

        val stillInterrupted = onOwnThread {
            Thread.currentThread().interrupt()
            events.forEach { sender.sendBlocking(it) }
            Thread.currentThread().isInterrupted
        }

        assertThat(recorder.events).containsExactlyElementsIn(events).inOrder()
        assertThat(stillInterrupted).isTrue()
    }

    /**
     * The listeners are called on the thread that sends, so an interrupt of it while a listener is suspended
     * ends that one call. The event still reaches the listeners after it, and so does every later event.
     */
    @Test
    fun `an interrupt during a listener call cuts only that call short, and the thread is still interrupted afterwards`() {
        var reachedTheEndOfTheCall = false
        val interrupted = object : FlowListener {
            override suspend fun onFlowStarted(event: FlowStarted) {
                Thread.currentThread().interrupt()
                delay(LONGER_THAN_THE_TEST_MS)
                reachedTheEndOfTheCall = true
            }
        }
        val recorder = Recorder()
        val sender = EventSender(listOf(interrupted, recorder))

        val stillInterrupted = onOwnThread {
            events.forEach { sender.sendBlocking(it) }
            Thread.currentThread().isInterrupted
        }

        assertThat(reachedTheEndOfTheCall).isFalse()
        assertThat(recorder.events).containsExactlyElementsIn(events).inOrder()
        assertThat(stillInterrupted).isTrue()
    }

    @Test
    fun `the listeners are called on the thread that sends`() {
        val calledOn = CopyOnWriteArrayList<Thread>()
        val listener = object : FlowListener {
            override suspend fun onFlowStarted(event: FlowStarted) {
                calledOn += Thread.currentThread()
            }
        }
        val sender = EventSender(listOf(listener))

        val sentFrom = onOwnThread {
            sender.sendBlocking(flowStarted)
            Thread.currentThread()
        }

        assertThat(calledOn).containsExactly(sentFrom)
    }

    @Test
    fun `a thread that is not interrupted is not interrupted afterwards`() {
        val sender = EventSender(listOf(Recorder()))

        val interrupted = onOwnThread {
            events.forEach { sender.sendBlocking(it) }
            Thread.currentThread().isInterrupted
        }

        assertThat(interrupted).isFalse()
    }

    @Test
    fun `a listener that throws an Error is logged like any other, and the listeners after it get the event`() {
        val thrower = object : FlowListener {
            override suspend fun onFlowStarted(event: FlowStarted) = TODO("not written yet")
            override suspend fun onStepStarted(event: StepStarted) = throw AssertionError("on purpose")
            override suspend fun onStepFinished(event: StepFinished) = throw StackOverflowError("on purpose")
        }
        val recorder = Recorder()
        val sender = EventSender(listOf(thrower, recorder))

        onOwnThread { events.forEach { sender.sendBlocking(it) } }

        assertThat(recorder.events).containsExactlyElementsIn(events).inOrder()
    }

    private companion object {
        const val LONGER_THAN_THE_TEST_MS = 60_000L
    }
}
