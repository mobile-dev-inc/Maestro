package maestro.flowrunner

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowEvent
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowExecutor
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import maestro.utils.artifacts.ArtifactManifest
import java.time.Instant
import kotlin.time.Duration

/** What a [ScriptedFlowExecutor] does with one flow. */
sealed interface Script {

    /** The flow starts, runs one step, which takes [takes], and ends with this verdict. */
    data class Ends(val verdict: Verdict, val failure: Failure? = null, val takes: Duration = Duration.ZERO) : Script

    /** The flow does not load: no [FlowStarted], and a [FlowFinished] with this failure. */
    data class DoesNotLoad(val failure: Failure) : Script

    /** The flow starts and then waits until the caller cancels. */
    data object WaitsUntilCancelled : Script

    /** The executor breaks the contract: it throws this from `execute`, and sends nothing. */
    data class Throws(val exception: Exception) : Script
}

/** One call of [ScriptedFlowExecutor.execute]. */
data class Execution(val flowId: String, val device: String, val options: FlowOptions)

/**
 * An executor for the runner's tests. Its device is a string. Each flow does what [scripts] says for its
 * id, and passes when it says nothing. It follows the contract's listener rules: a listener that throws
 * changes nothing, and the events after a cancel are sent from where the cancel cannot interrupt them. A
 * cancellation that comes out of a listener is not swallowed: it ends the execution.
 *
 * Unless a script says to wait, the executor never suspends of its own accord, so it does not notice a
 * cancel. A runner that relied on the executor to notice one would go on to the next flow.
 *
 * @param afterExecution called with the flow's id when an execution is over, just before `execute` returns.
 */
class ScriptedFlowExecutor(
    private val scripts: Map<String, Script> = emptyMap(),
    private val afterExecution: (String) -> Unit = {},
) : FlowExecutor<String> {

    /** Every call of [execute], in order. */
    val executions = mutableListOf<Execution>()

    /** Every event sent, in order. */
    val sent = mutableListOf<FlowEvent>()

    /** Completes when a flow scripted to wait has started waiting. */
    val waiting = CompletableDeferred<Unit>()

    override fun readFlow(flowFile: FlowFile): FlowInfo = error("The runner reads no flow")

    override suspend fun execute(flowFile: FlowFile, device: String, options: FlowOptions, listeners: List<FlowListener>): FlowExecutionResult {
        val flowId = flowFile.id
        executions.add(Execution(flowId, device, options))
        return when (val script = scripts[flowId] ?: Script.Ends(Verdict.Passed)) {
            is Script.Throws -> throw script.exception
            is Script.DoesNotLoad -> finish(flowId, FlowExecutionResult(Verdict.Failed, script.failure, ArtifactManifest()), listeners)
            is Script.Ends -> {
                start(flowId, listeners)
                if (script.takes > Duration.ZERO) delay(script.takes)
                finish(flowId, FlowExecutionResult(script.verdict, script.failure, ArtifactManifest()), listeners)
            }
            Script.WaitsUntilCancelled -> {
                start(flowId, listeners)
                try {
                    waiting.complete(Unit)
                    awaitCancellation()
                } catch (e: CancellationException) {
                    val cancelled = Cancelled(FailureCodes.CANCELLED, "The executor was cancelled")
                    withContext(NonCancellable) {
                        finish(flowId, FlowExecutionResult(Verdict.Cancelled, cancelled, ArtifactManifest()), listeners)
                    }
                    throw e
                }
            }
        }
    }

    private suspend fun start(flowId: String, listeners: List<FlowListener>) {
        val flowStarted =
            FlowStarted(flowId, name = "Flow $flowId", tags = emptyList(), appId = null, startedAt = Instant.now())
        send(flowStarted, listeners) { it.onFlowStarted(flowStarted) }
        val stepStarted =
            StepStarted(flowId, 0, null, "/commands/0", "launchApp", "Launch app", java.nio.file.Path.of(flowId), 1, Instant.now())
        send(stepStarted, listeners) { it.onStepStarted(stepStarted) }
        val stepFinished = StepFinished(flowId, 0, StepOutcome.Passed, null, emptyList(), Instant.now())
        send(stepFinished, listeners) { it.onStepFinished(stepFinished) }
    }

    private suspend fun finish(flowId: String, result: FlowExecutionResult, listeners: List<FlowListener>): FlowExecutionResult {
        val flowFinished = FlowFinished(flowId, result, Instant.now())
        send(flowFinished, listeners) { it.onFlowFinished(flowFinished) }
        afterExecution(flowId)
        return result
    }

    private suspend fun send(event: FlowEvent, listeners: List<FlowListener>, call: suspend (FlowListener) -> Unit) {
        sent.add(event)
        listeners.forEach { listener ->
            try {
                call(listener)
            } catch (e: Exception) {
                // A listener that throws changes nothing, unless what it throws is a cancellation.
                if (e is CancellationException) throw e
            }
        }
    }
}

/**
 * A listener that records every event it gets, the runner's two included. It suspends before it records, as
 * a listener that writes to a file would, so an event sent from a cancelled coroutine is not recorded.
 *
 * @param failsOn the listener throws for an event this returns true for, after recording it.
 */
class RecordingSuiteListener(private val failsOn: (Any) -> Boolean = { false }) : FlowSuiteListener {

    /** Every event received, in order. */
    val events = mutableListOf<Any>()

    override suspend fun onSuiteStarted(event: SuiteStarted) = record(event)

    override suspend fun onFlowStarted(event: FlowStarted) = record(event)

    override suspend fun onStepStarted(event: StepStarted) = record(event)

    override suspend fun onStepFinished(event: StepFinished) = record(event)

    override suspend fun onFlowFinished(event: FlowFinished) = record(event)

    override suspend fun onSuiteFinished(event: SuiteFinished) = record(event)

    private suspend fun record(event: Any) {
        yield()
        events.add(event)
        check(!failsOn(event)) { "The listener fails on $event" }
    }
}

/**
 * A listener that does something when an event arrives and never suspends, so a cancel does not stop it
 * from getting the events that follow. It records every event before it acts on it.
 *
 * @param act called with each event. It may throw, or cancel the run.
 */
class ActingSuiteListener(private val act: (Any) -> Unit = {}) : FlowSuiteListener {

    /** Every event received, in order. */
    val events = mutableListOf<Any>()

    override suspend fun onSuiteStarted(event: SuiteStarted) = receive(event)

    override suspend fun onFlowStarted(event: FlowStarted) = receive(event)

    override suspend fun onStepStarted(event: StepStarted) = receive(event)

    override suspend fun onStepFinished(event: StepFinished) = receive(event)

    override suspend fun onFlowFinished(event: FlowFinished) = receive(event)

    override suspend fun onSuiteFinished(event: SuiteFinished) = receive(event)

    private fun receive(event: Any) {
        events.add(event)
        act(event)
    }
}
