package maestro.flowrunner

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowExecutor
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import org.slf4j.LoggerFactory
import kotlin.io.path.nameWithoutExtension
import kotlin.time.TimeSource

/**
 * Runs a suite. It is an interface so that a client's tests can put a fake in its place.
 * [SequentialFlowSuiteRunner] is the implementation.
 */
interface FlowSuiteRunner {

    /**
     * Executes the flows of a suite on one device, one after another, and reports what happened.
     *
     * The ordered flows run first, in order. When one of them does not pass and
     * [FlowSuite.orderedFlowsContinueOnFailure] is false, the rest of the ordered flows are not run. The other
     * flows run after the ordered ones either way, and a failure among them stops nothing. "Does not pass"
     * is any verdict but [Verdict.Passed].
     *
     * Listeners get [SuiteStarted], then every event of every execution, unchanged and in order, then
     * [SuiteFinished]. See [FlowSuiteListener] for the rules.
     *
     * A flow that does not pass is an entry of the result, not an exception. The caller stops a run by
     * cancelling the coroutine: the execution in flight ends as cancelled, the flows after it are not run
     * and no options are asked for them, [SuiteFinished] is sent, and the cancellation is rethrown. The
     * runner looks for a cancel itself before it starts each flow, so this holds for an executor that does
     * not notice one. A cancel that arrives after the last flow, or while [SuiteFinished] is sent, is
     * rethrown too, and the entries keep the verdicts the flows ended with. If [optionsFor] throws, the run
     * ends the same way, with that exception.
     *
     * **The result is the suite's final word on every flow**, and [SuiteFinished] carries it. An entry's
     * verdict and failure are what [FlowExecutor.execute] returned. The runner sends no event in an
     * executor's place: when an executor throws, which the contract does not allow, listeners get no
     * [maestro.flowexecutor.contract.FlowFinished] for that flow, and its entry is the only record of it.
     *
     * The runner does not retry a flow, run two flows at once, or limit how long one takes.
     *
     * @param suite the flows to run.
     * @param executor executes each flow.
     * @param device the device every flow runs on. The caller connects it and keeps it.
     * @param optionsFor gives the options of one flow's execution. The runner asks once for each flow, just
     * before it executes it, because each execution needs an output folder of its own.
     * @param listeners receive the events of every execution, and the runner's own two events.
     * @return one entry for each flow of the suite.
     */
    suspend fun <Device> run(
        suite: FlowSuite,
        executor: FlowExecutor<Device>,
        device: Device,
        optionsFor: (FlowFile) -> FlowOptions,
        listeners: List<FlowSuiteListener> = emptyList(),
    ): FlowSuiteResult
}

/**
 * Runs a suite's flows one after another.
 *
 * An executor must return a result and throw only when the caller cancels. If one throws anything else,
 * the runner logs it, gives that flow the verdict [Verdict.Errored] with an [InternalError], and goes on
 * with the suite. The flow then counts as one that did not pass. A cancellation the executor throws when
 * nobody cancelled the run is treated the same way.
 */
class SequentialFlowSuiteRunner : FlowSuiteRunner {

    override suspend fun <Device> run(
        suite: FlowSuite,
        executor: FlowExecutor<Device>,
        device: Device,
        optionsFor: (FlowFile) -> FlowOptions,
        listeners: List<FlowSuiteListener>,
    ): FlowSuiteResult {
        val results = mutableListOf<FlowResult>()
        // Executes one flow and records its entry. The entry is recorded even when the call throws a cancellation.
        // An executor need not notice a cancel, so the runner looks for one itself before each thing it starts.
        val executeAndRecord: suspend (FlowFile) -> FlowResult.Executed = { flowFile ->
            currentCoroutineContext().ensureActive()
            val options = optionsFor(flowFile)
            currentCoroutineContext().ensureActive()
            execute(flowFile, executor, device, options, listeners, results::add)
        }
        try {
            notify(listeners, "SuiteStarted") { it.onSuiteStarted(SuiteStarted(suite.flows)) }
            currentCoroutineContext().ensureActive()
            for (flowFile in suite.orderedFlows) {
                val result = executeAndRecord(flowFile)
                if (result.verdict != Verdict.Passed && !suite.orderedFlowsContinueOnFailure) {
                    logger.info("Flow {} did not pass, so the ordered flows after it are not run", result.flowId)
                    break
                }
            }
            results += suite.orderedFlows.drop(results.size).map { FlowResult.NotRun(it) }
            suite.otherFlows.forEach { executeAndRecord(it) }
            currentCoroutineContext().ensureActive()
        } finally {
            // When the run ends early, the flows it did not get to are not run. A cancelled coroutine cannot
            // call a listener that suspends, so the last event is sent from where the cancel cannot reach.
            results += suite.flows.drop(results.size).map { FlowResult.NotRun(it) }
            withContext(NonCancellable) {
                notify(listeners, "SuiteFinished") { it.onSuiteFinished(SuiteFinished(FlowSuiteResult(results.toList()))) }
            }
        }
        // A cancel that arrived while SuiteFinished was sent.
        currentCoroutineContext().ensureActive()
        return FlowSuiteResult(results.toList())
    }

    private suspend fun <Device> execute(
        flowFile: FlowFile,
        executor: FlowExecutor<Device>,
        device: Device,
        options: FlowOptions,
        listeners: List<FlowSuiteListener>,
        record: (FlowResult) -> Unit,
    ): FlowResult.Executed {
        val watcher = ExecutionWatcher()
        val started = TimeSource.Monotonic.markNow()
        fun entry(verdict: Verdict, failure: Failure?) = FlowResult.Executed(
            flowFile = flowFile,
            name = watcher.name ?: flowFile.path.nameWithoutExtension,
            verdict = verdict,
            failure = failure,
            duration = started.elapsedNow(),
        )

        val entry = try {
            val result = executor.execute(flowFile, device, options, listOf(watcher) + listeners)
            entry(result.verdict, result.failure)
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) {
                // The caller cancelled the run. The executor's last event says how the flow ended, if it sent one.
                val result = watcher.result
                record(
                    if (result != null) {
                        entry(result.verdict, result.failure)
                    } else {
                        entry(Verdict.Cancelled, Cancelled(FailureCodes.CANCELLED, "The run was cancelled"))
                    },
                )
                throw e
            }
            entry(Verdict.Errored, executorThrew(flowFile, e))
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            entry(Verdict.Errored, executorThrew(flowFile, e))
        }
        return entry.also(record)
    }

    /** The failure of a flow whose executor threw, which the contract does not allow. */
    private fun executorThrew(flowFile: FlowFile, exception: Exception): InternalError {
        logger.error("The executor threw while executing {} instead of returning a result", flowFile.id, exception)
        return InternalError(
            code = FailureCodes.INTERNAL_ERROR,
            message = "The executor threw instead of returning a result: $exception",
            detail = exception.stackTraceToString(),
        )
    }

    /**
     * Sends one of the runner's own events to every listener, in order. Whatever a listener throws, an
     * [Error] included, is logged, and the next listener still gets the event. A cancellation is the one
     * exception: when the caller has cancelled the run, it goes on.
     */
    private suspend fun notify(listeners: List<FlowSuiteListener>, event: String, call: suspend (FlowSuiteListener) -> Unit) {
        for (listener in listeners) {
            try {
                call(listener)
            } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
                if (e is CancellationException) currentCoroutineContext().ensureActive()
                logger.warn("A listener threw from {}. The run goes on.", event, e)
            }
        }
    }

    /** Reads off an execution's events what the runner's result needs: the flow's name, and how it ended. */
    private class ExecutionWatcher : FlowListener {
        var name: String? = null
        var result: FlowExecutionResult? = null

        override suspend fun onFlowStarted(event: FlowStarted) {
            name = event.name
        }

        override suspend fun onFlowFinished(event: FlowFinished) {
            result = event.result
        }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(SequentialFlowSuiteRunner::class.java)
    }
}
