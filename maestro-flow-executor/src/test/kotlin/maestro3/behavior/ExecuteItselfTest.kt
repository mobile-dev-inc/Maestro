package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import maestro.flowexecutor.conformance.Bundle
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.Scripts
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import maestro.flowexecutor.maestro3.executor.FlowExecution
import maestro.flowexecutor.maestro3.interpreter.Clock
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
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

    /**
     * Evidence capture writes the failed step's files while it handles `StepFinished`, so their announcements
     * are waiting when the listener after it throws from that same event.
     */
    @Test
    fun `an Error a listener throws from an event does not keep back the events that were waiting for it, nor FlowFinished`() {
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        val unfinished = object : FlowListener {
            override suspend fun onStepFinished(event: StepFinished) = TODO()
        }
        val after = Noting()

        val execution = executeItself(ONE_TAP, device, listeners = listOf(unfinished, after))

        assertThat(execution.thrown).isInstanceOf(NotImplementedError::class.java)
        val stepFinished = after.heard.indexOf("StepFinished")
        assertThat(stepFinished).isAtLeast(0)
        assertThat(after.heard.subList(stepFinished + 1, after.heard.lastIndex))
            .containsAtLeast("screenshots/step-000.png", "screen-hierarchy/step-000.json")
        assertThat(after.heard.lastOrNull()).isEqualTo("FlowFinished")
        assertThat(execution.hasManifest).isTrue()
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

    /**
     * The caller's dispatcher has one thread, and the flow has a script, which is checked as the flow loads. A
     * load made on the caller's thread would check it there.
     */
    @Test
    fun `the flow is loaded where a thread may block, and not on the caller's thread`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{1 + 1}
        """
        val checkedOn = CopyOnWriteArrayList<Thread>()
        val callers = Executors.newSingleThreadExecutor()

        val execution = try {
            val callersThread = callers.submit<Thread> { Thread.currentThread() }.get()
            executeItself(flow, context = callers.asCoroutineDispatcher(), scripts = { ScriptsNotingTheCheck(it, checkedOn) })
                .also { assertThat(checkedOn).doesNotContain(callersThread) }
        } finally {
            callers.shutdown()
        }

        assertThat(execution.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(checkedOn).isNotEmpty()
    }

    /** The script engine it is given, which notes the thread each syntax check is made on. */
    private class ScriptsNotingTheCheck(private val real: Scripts, private val checkedOn: MutableList<Thread>) : Scripts by real {
        override fun syntaxError(source: String): String? {
            checkedOn += Thread.currentThread()
            return real.syntaxError(source)
        }
    }

    /** Keeps the name of every event it hears, in order, and for a file that was written its path. */
    private class Noting : FlowListener {
        private val events = CopyOnWriteArrayList<String>()

        val heard: List<String>
            get() = events.toList()

        override suspend fun onStepStarted(event: StepStarted) {
            events += "StepStarted"
        }

        override suspend fun onStepFinished(event: StepFinished) {
            events += "StepFinished"
        }

        override suspend fun onArtifactWritten(event: ArtifactWritten) {
            events += event.relativePath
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
     * @param context what the coroutine `execute` is called in has beside its job, such as the caller's dispatcher.
     * @param scripts puts something over the script engine the execution built.
     */
    private fun executeItself(
        flow: String,
        device: FakeDevice = FakeDevice(),
        listeners: List<FlowListener> = emptyList(),
        withJob: Boolean = true,
        context: CoroutineContext = EmptyCoroutineContext,
        scripts: (Scripts) -> Scripts = { it },
    ): Itself = inWorkspace(mapOf("flow.yaml" to flow)) { workspace ->
        inWorkspace(emptyMap()) { outputDir ->
            val execution = FlowExecution(
                flowFile = FlowFile(workspace.resolve("flow.yaml"), workspace),
                options = FlowOptions(env = emptyMap(), outputDir = outputDir),
                listeners = listeners,
                clock = Clock { Instant.now() },
                device = device,
            )
            val counting = CountingScripts(scripts(execution.ports.scripts))
            val call: suspend () -> FlowExecutionResult = { execution.execute(execution.ports.copy(scripts = counting)) }
            val outcome = if (withJob) runBlocking(context) { runCatching { call() } } else withoutJob(call)
            Itself(outcome.exceptionOrNull(), outcome.getOrNull(), Files.isRegularFile(outputDir.resolve(Bundle.MANIFEST)), counting.closes)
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
