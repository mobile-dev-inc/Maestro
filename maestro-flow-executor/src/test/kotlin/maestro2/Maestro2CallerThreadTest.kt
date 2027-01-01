package maestro.flowexecutor.maestro2

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import maestro.flowexecutor.conformance.RecordingFlowListener
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.FlowEvent
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

/**
 * A caller that runs `execute` inside `runBlocking`, as a command line does, with a listener that needs the
 * caller's own thread to make progress. The executor calls listeners from `Orchestra`'s callbacks by blocking
 * that thread, so such a listener finishes only if the thread keeps running the caller's other coroutines
 * while it is blocked.
 *
 * Each test runs on a thread of its own and fails when that thread has not finished in time, because an
 * execution that waits for itself would otherwise hang the test run.
 */
class Maestro2CallerThreadTest {

    @TempDir
    lateinit var dir: Path

    /** Calls [handle] for every event, whichever method it arrives by. */
    private class EveryEvent(private val handle: suspend (FlowEvent) -> Unit) : FlowListener {
        override suspend fun onFlowStarted(event: FlowStarted) = handle(event)
        override suspend fun onStepStarted(event: StepStarted) = handle(event)
        override suspend fun onStepFinished(event: StepFinished) = handle(event)
        override suspend fun onArtifactWritten(event: ArtifactWritten) = handle(event)
        override suspend fun onFlowFinished(event: FlowFinished) = handle(event)
    }

    private class Executed(val result: FlowExecutionResult, val recorded: List<FlowEvent>, val caller: Thread)

    /** Executes a flow with an inline `runFlow` from inside `runBlocking`, with the listener [listenerIn] makes. */
    private fun executeInRunBlocking(listenerIn: suspend (callerContext: CoroutineContext) -> Pair<FlowListener, suspend () -> Unit>): Executed {
        val workspace = TestWorkspace(dir)
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - runFlow:
                commands:
                  - assertVisible: ${FakeDevices.VISIBLE_TEXT}
                  - back
            """,
        )
        val outputDir = workspace.newOutputDir()
        val recorder = RecordingFlowListener(outputDir)
        var executed: Executed? = null
        var thrown: Throwable? = null
        val caller = thread(isDaemon = true, name = "caller-in-runBlocking") {
            try {
                runBlocking {
                    coroutineScope {
                        val (listener, whenDone) = listenerIn(coroutineContext)
                        val result = Executions.executor().execute(
                            flow,
                            FakeDevices.device(),
                            FlowOptions(emptyMap(), outputDir),
                            listOf(listener, recorder),
                        )
                        whenDone()
                        executed = Executed(result, recorder.events, Thread.currentThread())
                    }
                }
            } catch (@Suppress("TooGenericExceptionCaught") failed: Throwable) {
                thrown = failed
            }
        }
        caller.join(LIMIT_MS)
        assertWithMessage("whether the execution is still going on after $LIMIT_MS ms. It waits for the thread it is blocking")
            .that(caller.isAlive).isFalse()
        thrown?.let { throw it }
        return checkNotNull(executed)
    }

    @Test
    fun `a listener that sends to a channel read by another coroutine of the caller's runBlocking does not stop the execution`() {
        val received = CopyOnWriteArrayList<FlowEvent>()

        val executed = executeInRunBlocking {
            // A rendezvous channel: each send waits until the reader, a coroutine on the caller's thread, takes it.
            val channel = Channel<FlowEvent>()
            val reader = CoroutineScope(it).launch { for (event in channel) received += event }
            EveryEvent { event -> channel.send(event) } to suspend {
                channel.close()
                reader.join()
            }
        }

        assertThat(executed.result.verdict).isEqualTo(Verdict.Passed)
        assertThat(received).containsExactlyElementsIn(executed.recorded).inOrder()
        assertThat(received.filterIsInstance<StepStarted>()).hasSize(STEPS_OF_THE_FLOW)
    }

    @Test
    fun `a listener that switches to the caller's runBlocking dispatcher does not stop the execution`() {
        val received = CopyOnWriteArrayList<FlowEvent>()
        val threads = CopyOnWriteArrayList<Thread>()

        val executed = executeInRunBlocking { callerContext ->
            val callerDispatcher = checkNotNull(callerContext[ContinuationInterceptor])
            EveryEvent { event ->
                withContext(callerDispatcher) {
                    threads += Thread.currentThread()
                    received += event
                }
            } to suspend { }
        }

        assertThat(executed.result.verdict).isEqualTo(Verdict.Passed)
        assertThat(received).containsExactlyElementsIn(executed.recorded).inOrder()
        assertThat(threads.toSet()).containsExactly(executed.caller)
    }

    private companion object {
        const val LIMIT_MS = 60_000L

        /** The two top-level commands and the two inside the `runFlow`. */
        const val STEPS_OF_THE_FLOW = 4
    }
}
