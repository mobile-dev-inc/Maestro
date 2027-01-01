package maestro.cli.runner

import maestro.cli.model.FlowStatus
import maestro.cli.util.PrintUtils
import maestro.cli.view.TestSuiteStatusView
import maestro.cli.view.TestSuiteStatusView.TestSuiteViewModel
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import maestro.flowrunner.FlowResult
import maestro.flowrunner.FlowSuite
import maestro.flowrunner.FlowSuiteListener
import maestro.flowrunner.SuiteFinished
import maestro.flowrunner.SuiteStarted
import java.time.Instant
import kotlin.io.path.nameWithoutExtension
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Shows a suite run as `maestro test` shows several flows: one line for each flow as it ends, and the count
 * of flows that passed or failed at the end.
 *
 * @param suite the suite that runs. It says which flows are ordered, so the view can say when the rest of
 * them are not run because one did not pass.
 */
class SuiteViewListener(private val suite: FlowSuite) : FlowSuiteListener {

    private class Executing(val name: String, val startedAt: Instant) {
        val failures = CommandFailures()
    }

    private val executing = HashMap<String, Executing>()
    private val shown = mutableListOf<TestSuiteViewModel.FlowResult>()

    /** How many lines were shown for each flow id, to find at the end the flows that got none. */
    private val shownById = HashMap<String, Int>()
    private val orderedFlowIds = suite.orderedFlows.map { it.id }.toSet()
    private var saidOrderedFlowsStop = false
    private var startedAt = System.currentTimeMillis()

    override suspend fun onSuiteStarted(event: SuiteStarted) {
        startedAt = System.currentTimeMillis()
        PrintUtils.message("Waiting for flows to complete...")
    }

    override suspend fun onFlowStarted(event: FlowStarted) {
        executing[event.flowId] = Executing(event.name, event.startedAt)
    }

    override suspend fun onStepFinished(event: StepFinished) {
        executing[event.flowId]?.failures?.record(event)
    }

    override suspend fun onFlowFinished(event: FlowFinished) {
        // A flow that did not load sent no FlowStarted, so it has its file's name and no duration to speak of.
        val flow = executing.remove(event.flowId)
        val passed = event.result.verdict == Verdict.Passed
        val name = flow?.name ?: nameOfFile(event.flowId)
        show(
            flowId = event.flowId,
            name = name,
            passed = passed,
            duration = flow?.let { (event.finishedAt.toEpochMilli() - it.startedAt.toEpochMilli()).milliseconds } ?: Duration.ZERO,
            error = flow?.failures?.messageBesideFlow(event.result),
        )

        if (!passed && event.flowId in orderedFlowIds && !suite.orderedFlowsContinueOnFailure && !saidOrderedFlowsStop) {
            saidOrderedFlowsStop = true
            PrintUtils.message("Flow $name failed and continueOnFailure is set to false, aborting running sequential Flows")
            println()
        }
    }

    override suspend fun onSuiteFinished(event: SuiteFinished) {
        // A flow whose executor threw sent no FlowFinished. The suite's result is the only record of it.
        val notShownYet = HashMap(shownById)
        event.result.flows.filterIsInstance<FlowResult.Executed>().forEach { entry ->
            val left = notShownYet[entry.flowId] ?: 0
            if (left > 0) {
                notShownYet[entry.flowId] = left - 1
            } else {
                show(entry.flowId, entry.name, entry.verdict == Verdict.Passed, entry.duration, error = null)
            }
        }

        val passed = shown.all { it.status == FlowStatus.SUCCESS }
        TestSuiteStatusView.showSuiteResult(
            TestSuiteViewModel(
                status = if (passed) FlowStatus.SUCCESS else FlowStatus.ERROR,
                // Whole milliseconds, as the flows' durations are.
                duration = (System.currentTimeMillis() - startedAt).milliseconds,
                flows = shown.toList(),
            ),
            uploadUrl = "",
        )
    }

    private fun show(flowId: String, name: String, passed: Boolean, duration: Duration, error: String?) {
        val result = TestSuiteViewModel.FlowResult(
            name = name,
            status = if (passed) FlowStatus.SUCCESS else FlowStatus.ERROR,
            duration = duration,
            error = error,
        )
        TestSuiteStatusView.showFlowCompletion(result)
        // The count at the end is of these lines, without the message beside each.
        shown += result.copy(error = null)
        shownById[flowId] = (shownById[flowId] ?: 0) + 1
    }

    private fun nameOfFile(flowId: String): String =
        suite.flows.firstOrNull { it.id == flowId }?.path?.nameWithoutExtension ?: flowId
}
