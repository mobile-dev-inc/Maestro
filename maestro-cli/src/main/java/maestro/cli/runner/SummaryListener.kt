package maestro.cli.runner

import maestro.cli.model.FlowStatus
import maestro.cli.model.TestExecutionSummary
import maestro.cli.util.FileUtils.toCwdRelativeOrAbsoluteString
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import maestro.flowrunner.FlowResult
import maestro.flowrunner.FlowSuiteListener
import maestro.flowrunner.SuiteFinished
import maestro.flowrunner.SuiteStarted
import maestro.orchestra.debug.CommandStatus
import java.time.Instant
import kotlin.io.path.nameWithoutExtension
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Collects a suite run into the [TestExecutionSummary] the report formats are written from.
 *
 * @param deviceName the name of the device the suite runs on, which a report names.
 * @param captureSteps whether each flow's commands are listed, which only the detailed HTML report shows.
 * @param flowInfo the flow as it was read, for the properties a flow declares. No event carries those.
 * @param now the wall clock in milliseconds, which the suite's start time and duration are read from.
 */
class SummaryListener(
    private val deviceName: String?,
    private val captureSteps: Boolean,
    private val flowInfo: (FlowFile) -> FlowInfo?,
    private val now: () -> Long = System::currentTimeMillis,
) : FlowSuiteListener {

    /** One row of a flow's steps. A command that executes again, in a loop or a retry, replaces its row. */
    private class Step(val position: Int, val description: String, val startedAt: Instant) {
        var status = CommandStatus.RUNNING
        var finishedAt: Instant? = null
    }

    private class Executing(val name: String, val tags: List<String>, val startedAt: Instant) {
        val failures = CommandFailures()
        val stepsByCommand = LinkedHashMap<String, Step>()
        val stepsById = HashMap<Int, Step>()
    }

    private var flowFiles = emptyMap<String, FlowFile>()
    private val executing = HashMap<String, Executing>()
    private val results = mutableListOf<TestExecutionSummary.FlowResult>()
    private val reportedById = HashMap<String, Int>()
    private var startTime = 0L

    /** The summary of the run. Null until the run has ended. */
    var summary: TestExecutionSummary? = null
        private set

    override suspend fun onSuiteStarted(event: SuiteStarted) {
        startTime = now()
        flowFiles = event.flows.associateBy { it.id }
    }

    override suspend fun onFlowStarted(event: FlowStarted) {
        executing[event.flowId] = Executing(event.name, event.tags, event.startedAt)
    }

    override suspend fun onStepStarted(event: StepStarted) {
        val flow = executing[event.flowId] ?: return
        if (!captureSteps) return
        val step = Step(event.stepId, event.description, event.startedAt)
        flow.stepsByCommand[event.commandId] = step
        flow.stepsById[event.stepId] = step
    }

    override suspend fun onStepFinished(event: StepFinished) {
        val flow = executing[event.flowId] ?: return
        flow.failures.record(event)
        val step = flow.stepsById.remove(event.stepId) ?: return
        step.finishedAt = event.finishedAt
        step.status = when (event.outcome) {
            is StepOutcome.Passed -> CommandStatus.COMPLETED
            is StepOutcome.Skipped -> CommandStatus.SKIPPED
            is StepOutcome.Warned -> CommandStatus.WARNED
            is StepOutcome.Failed -> CommandStatus.FAILED
        }
    }

    override suspend fun onFlowFinished(event: FlowFinished) {
        val flow = executing.remove(event.flowId)
        val flowFile = flowFiles[event.flowId]
        val passed = event.result.verdict == Verdict.Passed
        val message = flow?.failures?.messageInReport(event.result) ?: event.result.failure?.message
        report(
            flowId = event.flowId,
            result = TestExecutionSummary.FlowResult(
                name = flow?.name ?: flowFile?.path?.nameWithoutExtension ?: event.flowId,
                fileName = flowFile?.path?.nameWithoutExtension,
                filePath = flowFile?.path?.toCwdRelativeOrAbsoluteString(),
                status = if (passed) FlowStatus.SUCCESS else FlowStatus.ERROR,
                failure = message?.takeUnless { passed }?.let { TestExecutionSummary.Failure(it) },
                duration = flow?.let { (event.finishedAt.toEpochMilli() - it.startedAt.toEpochMilli()).milliseconds } ?: Duration.ZERO,
                startTime = (flow?.startedAt ?: event.finishedAt).toEpochMilli(),
                properties = flowFile?.let(flowInfo)?.properties,
                tags = flow?.tags,
                steps = flow?.let(::stepsOf).orEmpty(),
            ),
        )
    }

    override suspend fun onSuiteFinished(event: SuiteFinished) {
        // A flow whose executor threw sent no FlowFinished. The suite's result is the only record of it.
        val notReportedYet = HashMap(reportedById)
        event.result.flows.filterIsInstance<FlowResult.Executed>().forEach { entry ->
            val left = notReportedYet[entry.flowId] ?: 0
            if (left > 0) notReportedYet[entry.flowId] = left - 1 else report(entry.flowId, resultOf(entry))
        }

        val passed = results.all { it.status == FlowStatus.SUCCESS }
        summary = TestExecutionSummary(
            passed = passed,
            suites = listOf(
                TestExecutionSummary.SuiteResult(
                    passed = passed,
                    flows = results.toList(),
                    // Wall-clock time and not the sum of the flows, so the duration and the start time describe the same window.
                    duration = (now() - startTime).milliseconds,
                    startTime = startTime,
                    deviceName = deviceName,
                ),
            ),
            passedCount = results.count { it.status == FlowStatus.SUCCESS },
            totalTests = results.size,
        )
    }

    private fun report(flowId: String, result: TestExecutionSummary.FlowResult) {
        results += result
        reportedById[flowId] = (reportedById[flowId] ?: 0) + 1
    }

    private fun resultOf(entry: FlowResult.Executed): TestExecutionSummary.FlowResult {
        val passed = entry.verdict == Verdict.Passed
        return TestExecutionSummary.FlowResult(
            name = entry.name,
            fileName = entry.flowFile.path.nameWithoutExtension,
            filePath = entry.flowFile.path.toCwdRelativeOrAbsoluteString(),
            status = if (passed) FlowStatus.SUCCESS else FlowStatus.ERROR,
            failure = entry.failure?.takeUnless { passed }?.let { TestExecutionSummary.Failure(it.message) },
            duration = entry.duration,
            properties = flowInfo(entry.flowFile)?.properties,
        )
    }

    /** The flow's commands in the order they last started, numbered from 1. */
    private fun stepsOf(flow: Executing): List<TestExecutionSummary.StepResult> =
        flow.stepsByCommand.values.sortedBy { it.position }.mapIndexed { index, step ->
            TestExecutionSummary.StepResult(
                description = "${index + 1}. ${step.description}",
                status = step.status.toString(),
                duration = step.finishedAt?.let { durationText(it.toEpochMilli() - step.startedAt.toEpochMilli()) } ?: "<1ms",
            )
        }

    private fun durationText(millis: Long): String =
        if (millis >= MILLIS_IN_SECOND) "%.1fs".format(millis / MILLIS_IN_SECOND.toDouble()) else "${millis}ms"

    private companion object {
        const val MILLIS_IN_SECOND = 1000
    }
}
