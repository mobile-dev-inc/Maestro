package maestro.cli.runner

import maestro.cli.runner.resultview.CommandRow
import maestro.cli.runner.resultview.ResultView
import maestro.cli.runner.resultview.UiState
import maestro.cli.util.PrintUtils
import maestro.device.Device
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.CommandInfo
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.orchestra.debug.CommandStatus
import maestro.utils.Insight

/**
 * Shows one flow's execution in a [ResultView], command by command. It is what `maestro test` shows for a
 * single flow, and what `maestro record` puts over the video.
 *
 * The tree of commands comes from the flow as it was read, so every command is on screen as pending before
 * the flow starts. Events then update the rows: an event names its command by id, and a row is found by
 * that id.
 *
 * What it works out from the events, because no event says it directly:
 *
 * - **A `repeat`'s passes.** A new pass has begun when the first command inside the `repeat` starts again.
 *   The rows inside go back to pending, and the `repeat` row shows how many passes have completed.
 * - **A `retry`'s attempts.** A new attempt has begun when a command inside the `retry` starts after one
 *   inside it failed. The row then says which attempt failed and why.
 * - **Warnings.** The message of an optional command that did not pass is shown under the top-level command
 *   it is inside, and so is what a script prints.
 *
 * The `repeat` and the `retry` are known by the name the flow file gives them.
 *
 * When the flow ends it prints what is left to say: an error in place of the tree when the flow ended
 * somewhere other than at a command, and the message of the last command that failed.
 *
 * @param flow the flow, as the executor read it.
 * @param device the device the flow runs on, which the view names.
 * @param deviceIsGone asked when the flow ended somewhere other than at a command. The error is not shown
 * for a device that has shut down, because then the error is only the shutdown.
 */
class StepViewListener(
    private val flow: FlowInfo,
    private val device: Device?,
    private val view: ResultView,
    private val deviceIsGone: suspend () -> Boolean = { false },
) : FlowListener {

    private class Row(val info: CommandInfo, val subOnStart: List<Row>?, val sub: List<Row>?, val subOnComplete: List<Row>?) {
        var status = CommandStatus.PENDING
        var description = info.description
        var numberOfRuns: Int? = null
        val logMessages = mutableListOf<String>()
        var insight = Insight("", Insight.Level.NONE)
    }

    /** A step that has started and not finished. */
    private class OpenStep(val row: Row, val parent: OpenStep?) {
        /** For a `repeat`: the passes that have started. */
        var passes = 0

        /** For a `retry`: the attempts that have failed, and the failure of the last one until the next attempt starts. */
        var failedAttempts = 0
        var failureOfLastAttempt: Failure? = null

        val topLevel: OpenStep get() = parent?.topLevel ?: this
    }

    private val rowsById = HashMap<String, Row>()
    private val onFlowStart = flow.onFlowStart.map(::row)
    private val commands = flow.commands.map(::row)
    private val onFlowComplete = flow.onFlowComplete.map(::row)
    private val open = HashMap<Int, OpenStep>()
    private val failures = CommandFailures()

    /** Shows the flow with every command pending. Call it before the flow is executed. */
    fun showPending() = refresh()

    override suspend fun onStepStarted(event: StepStarted) {
        val row = rowsById[event.commandId] ?: return
        val parent = event.parentStepId?.let { open[it] }
        open[event.stepId] = OpenStep(row, parent)
        parent?.let { startedInside(it, row) }

        // The row is shown as running with the text it had, and then with the command as it was evaluated. A
        // view that prints a line when a command starts prints the first text, as it is written in the flow.
        row.status = CommandStatus.RUNNING
        refresh()
        row.description = event.description
        refresh()
    }

    override suspend fun onStepFinished(event: StepFinished) {
        failures.record(event)
        val step = open.remove(event.stepId) ?: return
        val row = step.row
        step.topLevel.row.logMessages += event.consoleOutput
        when (val outcome = event.outcome) {
            is StepOutcome.Passed -> {
                row.status = CommandStatus.COMPLETED
                if (step.passes > 0) row.numberOfRuns = step.passes
            }
            is StepOutcome.Skipped -> row.status = CommandStatus.SKIPPED
            is StepOutcome.Warned -> {
                step.topLevel.row.insight = Insight(outcome.failure.message, Insight.Level.WARNING)
                row.status = CommandStatus.WARNED
            }
            // A step that failed for another reason keeps the status it had: the flow ends with an error instead.
            is StepOutcome.Failed -> if (outcome.failure.isCommandFailure) {
                row.status = CommandStatus.FAILED
                step.parent?.takeIf { it.row.info.name == RETRY }?.failureOfLastAttempt = outcome.failure
            }
        }
        refresh()
    }

    override suspend fun onFlowFinished(event: FlowFinished) {
        val failure = event.result.failure
        if (failure != null && !failure.isCommandFailure && failure !is Cancelled && !deviceIsGone()) {
            view.setState(UiState.Error(failure.message))
        }
        (failures.lastCommandFailure ?: failure?.takeIf { it.isCommandFailure })?.let(::printFailure)
    }

    /** A step of [row] started inside the open step [parent]: works out what that says about [parent]. */
    private fun startedInside(parent: OpenStep, row: Row) {
        when (parent.row.info.name) {
            REPEAT -> if (row === parent.row.sub?.firstOrNull()) {
                parent.passes++
                if (parent.passes > 1) {
                    parent.row.sub?.forEach(::reset)
                    parent.row.numberOfRuns = parent.passes - 1
                }
            }
            RETRY -> parent.failureOfLastAttempt?.let { failure ->
                parent.failedAttempts++
                parent.failureOfLastAttempt = null
                parent.topLevel.row.insight = Insight(
                    "Retrying the commands due to an error: ${failure.message} while execution (Attempt ${parent.failedAttempts})",
                    Insight.Level.WARNING,
                )
            }
        }
    }

    /** Puts a row and the commands inside it back to pending, for the next pass of the `repeat` they are in. */
    private fun reset(row: Row) {
        row.status = CommandStatus.PENDING
        row.sub?.forEach(::reset)
    }

    private fun printFailure(failure: Failure) {
        PrintUtils.err(failure.message)
        (failure as? ExpectationFailed)?.detail?.let { PrintUtils.err(it) }
    }

    private fun row(info: CommandInfo): Row {
        val subflow = info.subflow
        val row = when {
            subflow != null -> Row(
                info = info,
                subOnStart = subflow.onFlowStart.takeIf { it.isNotEmpty() }?.map(::row),
                sub = subflow.commands.map(::row),
                subOnComplete = subflow.onFlowComplete.takeIf { it.isNotEmpty() }?.map(::row),
            )
            info.subcommands.isNotEmpty() -> Row(info, null, info.subcommands.map(::row), null)
            else -> Row(info, null, null, null)
        }
        rowsById[info.id] = row
        return row
    }

    private fun refresh() {
        view.setState(
            UiState.Running(
                flowName = flow.name,
                device = device,
                onFlowStartCommands = onFlowStart.map(::shown),
                onFlowCompleteCommands = onFlowComplete.map(::shown),
                commands = commands.map(::shown),
            ),
        )
    }

    private fun shown(row: Row): CommandRow = CommandRow(
        status = row.status,
        description = row.description,
        subOnStartCommands = row.subOnStart?.map(::shown),
        subOnCompleteCommands = row.subOnComplete?.map(::shown),
        numberOfRuns = row.numberOfRuns,
        subCommands = row.sub?.map(::shown),
        logMessages = row.logMessages.toList(),
        insight = row.insight,
    )

    private companion object {
        const val REPEAT = "repeat"
        const val RETRY = "retry"
    }
}
