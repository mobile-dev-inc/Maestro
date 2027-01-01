package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import maestro.flowexecutor.conformance.Bundle
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.executor.FlowExecution
import maestro.flowexecutor.maestro3.interpreter.Clock
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/**
 * What `execute` does where the harness cannot follow it: the harness fails a case when `execute` throws
 * anything but a cancellation, and always calls it in a coroutine that has a job. These cases call the same
 * `FlowExecution` themselves.
 */
class ExecuteItselfTest {

    /** `TODO()` throws `NotImplementedError`, which is an `Error` and not an `Exception`. */
    @Test
    fun `an Error a listener throws comes out of execute, after the event reached the other listeners and the execution ended`() {
        val unfinished = object : FlowListener {
            override suspend fun onStepStarted(event: StepStarted) = TODO()
        }
        val after = Noting()

        val execution = executeItself(ONE_TAP, listeners = listOf(unfinished, after))

        assertThat(execution.thrown).isInstanceOf(NotImplementedError::class.java)
        assertThat(after.heard).contains("StepStarted")
        assertThat(after.heard.lastOrNull()).isEqualTo("FlowFinished")
        assertThat(execution.hasManifest).isTrue()
        assertThat(execution.closes).isAtLeast(1)
    }

    @Test
    fun `an Error a step throws comes out of execute, after the execution ended`() {
        val device = FakeDevice { throw AssertionError("boom") }
        val listener = Noting()

        val execution = executeItself(ONE_TAP, device, listeners = listOf(listener))

        assertThat(execution.thrown).isInstanceOf(AssertionError::class.java)
        assertThat(execution.thrown).hasMessageThat().isEqualTo("boom")
        assertThat(listener.heard.lastOrNull()).isEqualTo("FlowFinished")
        assertThat(execution.hasManifest).isTrue()
        assertThat(execution.closes).isAtLeast(1)
    }

    /** A bare `suspend fun main()` has no job, and neither has a continuation started by hand, as here. */
    @Test
    fun `an execution whose context has no job executes the flow`() {
        val device = FakeDevice()

        val execution = executeItself(ONE_TAP, device, withJob = false)

        assertThat(execution.thrown).isNull()
        assertThat(execution.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(device.calls).containsExactly("perform", "stopOpen", "crash").inOrder()
        assertThat(execution.hasManifest).isTrue()
    }

    /** Keeps the name of every event it hears, in order. */
    private class Noting : FlowListener {
        private val events = CopyOnWriteArrayList<String>()

        val heard: List<String>
            get() = events.toList()

        override suspend fun onStepStarted(event: StepStarted) {
            events += "StepStarted"
        }

        override suspend fun onFlowFinished(event: FlowFinished) {
            events += "FlowFinished"
        }
    }

    /**
     * What came of one call of `execute`.
     *
     * @property thrown what `execute` threw, or null when it returned.
     * @property closes how many times the script engine was closed.
     */
    private class Itself(val thrown: Throwable?, val result: FlowExecutionResult?, val hasManifest: Boolean, val closes: Int)

    /**
     * Executes [flow] as the harness does, and gives what `execute` threw instead of failing for it.
     *
     * @param withJob whether the coroutine `execute` is called in has a job.
     */
    private fun executeItself(
        flow: String,
        device: FakeDevice = FakeDevice(),
        listeners: List<FlowListener> = emptyList(),
        withJob: Boolean = true,
    ): Itself = inWorkspace(mapOf("flow.yaml" to flow)) { workspace ->
        inWorkspace(emptyMap()) { outputDir ->
            val execution = FlowExecution(
                flowFile = FlowFile(workspace.resolve("flow.yaml"), workspace),
                options = FlowOptions(env = emptyMap(), outputDir = outputDir),
                listeners = listeners,
                clock = Clock { Instant.now() },
                device = device,
            )
            val scripts = CountingScripts(execution.ports.scripts)
            val call: suspend () -> FlowExecutionResult = { execution.execute(execution.ports.copy(scripts = scripts)) }
            val outcome = if (withJob) runBlocking { runCatching { call() } } else withoutJob(call)
            Itself(outcome.exceptionOrNull(), outcome.getOrNull(), Files.isRegularFile(outputDir.resolve(Bundle.MANIFEST)), scripts.closes)
        }
    }

    /** What [call] comes to when it is started in a context that holds nothing, a job included. */
    private fun <T> withoutJob(call: suspend () -> T): Result<T> {
        val ended = CompletableFuture<Result<T>>()
        call.startCoroutine(Continuation(EmptyCoroutineContext) { ended.complete(it) })
        return ended.get(LIMIT_SECONDS, TimeUnit.SECONDS)
    }

    private companion object {
        const val LIMIT_SECONDS = 30L

        const val ONE_TAP = """
            appId: com.example
            ---
            - tapOn: A
        """
    }
}
