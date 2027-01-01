package maestro.flowexecutor.maestro2

import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.CommandInfo
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.orchestra.MaestroCommand
import maestro.orchestra.Orchestra
import maestro.orchestra.debug.CommandOutcome
import maestro.orchestra.debug.OrchestraListener
import maestro.utils.artifacts.ArtifactKind
import java.time.Instant
import java.util.IdentityHashMap

/**
 * Turns what `Orchestra` reports about one execution into the contract's events.
 *
 * **Steps.** Step ids are counted here, from 0. `Orchestra`'s own sequence numbers also count the commands
 * the parser inserted, which get no step. The steps that have started and not finished are kept as a stack,
 * and the top of the stack is the parent of the next step: `Orchestra` executes one command at a time, and a
 * command inside another starts and finishes while the outer one is open. A hook is not a command, so a hook
 * command's parent is whatever is open around the hook: nothing at the top level, and the step of the command
 * that runs the subflow inside one.
 *
 * **Matching.** A callback is matched to its command by the command object itself, never by equality, because
 * two commands with the same content in different places are equal. A command that is not written in a file
 * is not known here, and everything reported about it is dropped.
 *
 * **Descriptions.** `Orchestra` reports a command's start before it evaluates the command, and the evaluated
 * command a moment later. `StepStarted` carries the evaluated description, so it is held until that arrives.
 * If the step ends first, because evaluating failed, it is sent with the description as written, and
 * `StepFinished` follows at once.
 *
 * **Console output.** `Orchestra` keeps what a command printed in a list per equal command, which is never
 * cleared: the second pass of a loop, or a second command with the same content, starts with the lines of
 * the first. So the lines each list has shown so far are counted here, per equal command as `Orchestra`
 * does, and a step gets only the lines that were added while it was open.
 *
 * Every method is called from the coroutine that runs the flow, one call at a time, so nothing is guarded.
 */
internal class StepTracker(
    private val flowId: String,
    private val flow: FlowInfo,
    private val written: IdentityHashMap<MaestroCommand, CommandInfo>,
    private val appIdIfNotEvaluated: String?,
    private val failures: Failures,
    private val events: EventSender,
) : OrchestraListener {

    private class OpenStep(val id: Int, val parentId: Int?, val command: MaestroCommand, val info: CommandInfo) {
        val startedAt: Instant = Instant.now()

        /** Whether `StepStarted` has been sent. */
        var announced = false

        /** What the step was warned for, which `Orchestra` reports just before it reports the warning. */
        var warning: Throwable? = null
        val consoleOutput = mutableListOf<String>()

        /** Screenshots taken before `StepStarted` was sent, announced right after it. */
        val screenshots = mutableListOf<String>()
    }

    private val startedAt: Instant = Instant.now()
    private var flowStarted = false
    private var nextStepId = 0
    private val open = ArrayList<OpenStep>()
    private val stepOfSequenceNumber = HashMap<Int, Int>()
    private val screenshotsBeforeStart = HashMap<Int, MutableList<String>>()
    private val announcedFiles = LinkedHashSet<String>()

    // Keyed by equality on purpose: this mirrors the map Orchestra keeps the lines in.
    private val consoleLinesSeen = HashMap<MaestroCommand, Int>()

    /** The failure of the first top-level step that failed. A top-level failure is what ends the flow's commands. */
    var firstTopLevelFailure: Failure? = null
        private set

    /** The failure of a top-level command the parser inserted, such as a config that does not evaluate. It has no step to carry it. */
    var insertedCommandFailure: Failure? = null
        private set

    /** The files announced so far, as paths relative to the output directory. */
    val announced: Set<String> get() = announcedFiles

    /** The step that `Orchestra`'s sequence number [sequenceNumber] became, or null for a command with no step. */
    fun stepOf(sequenceNumber: Int): Int? = stepOfSequenceNumber[sequenceNumber]

    /**
     * Sends `FlowStarted` unless it was sent. `Orchestra` reports the evaluated app id before the first
     * command, which is when this normally happens. An execution that ends before that still reports that
     * the flow loaded, with the app id as written when nothing in it needed evaluating.
     */
    fun startFlow(appId: String? = appIdIfNotEvaluated) {
        if (flowStarted) return
        flowStarted = true
        events.sendBlocking(FlowStarted(flowId, flow.name, flow.tags, appId?.takeIf { it.isNotBlank() }, startedAt))
    }

    /** Finishes every step that is still open as failed with [failure], innermost first. `Orchestra` reports no end for them. */
    fun finishOpenSteps(failure: Failure) {
        while (open.isNotEmpty()) finish(open.last(), StepOutcome.Failed(failure), Instant.now())
    }

    /** A step screenshot was written. `Orchestra` calls this from its artifact listener, which runs before this one. */
    fun onStepScreenshot(sequenceNumber: Int, relativePath: String) {
        val stepId = stepOfSequenceNumber[sequenceNumber]
        if (stepId == null) {
            // With a screenshot at every step, the shot is taken before the command's start is reported here.
            screenshotsBeforeStart.getOrPut(sequenceNumber) { mutableListOf() } += relativePath
            return
        }
        open.lastOrNull { it.id == stepId }?.let { announce(it) }
        announceScreenshot(stepId, relativePath)
    }

    override fun onAppIdResolved(appId: String?) = startFlow(appId)

    override fun onCommandStart(cmd: MaestroCommand, sequenceNumber: Int, depth: Int) {
        val info = written[cmd] ?: return
        val step = OpenStep(nextStepId++, open.lastOrNull()?.id, cmd, info)
        stepOfSequenceNumber[sequenceNumber] = step.id
        screenshotsBeforeStart.remove(sequenceNumber)?.let { step.screenshots += it }
        open += step
    }

    override fun onCommandMetadataUpdate(cmd: MaestroCommand, metadata: Orchestra.CommandMetadata) {
        val printed = newConsoleLines(cmd, metadata.logMessages)
        val step = open.lastOrNull { it.command === cmd } ?: return
        if (printed.isNotEmpty()) {
            // An update that brings output is not the one that brings the evaluated command: on a later pass of
            // a loop it still carries the evaluated command of the pass before.
            step.consoleOutput += printed
            return
        }
        metadata.evaluatedCommand?.let { announce(step, it.description()) }
    }

    override fun onCommandWarned(cmd: MaestroCommand, cause: Throwable?) {
        open.lastOrNull { it.command === cmd }?.warning = cause
    }

    override fun onCommandFinished(cmd: MaestroCommand, outcome: CommandOutcome, startedAt: Long, finishedAt: Long) {
        val index = open.indexOfLast { it.command === cmd }
        if (index < 0) {
            if (outcome is CommandOutcome.Failed && open.isEmpty() && cmd !in written) {
                insertedCommandFailure = insertedCommandFailure ?: failures.of(outcome.error)
            }
            return
        }
        val step = open[index]
        val stepOutcome = outcomeOf(step, outcome)
        val at = Instant.ofEpochMilli(finishedAt)
        // Orchestra finishes a command only after the commands inside it. A step still open above this one was
        // never reported as finished, so it ends the way this one does when that is a failure.
        val inherited = (stepOutcome as? StepOutcome.Failed)?.failure
            ?: InternalError(FailureCodes.INTERNAL_ERROR, "The step was still open when the step it is inside finished")
        while (open.size > index + 1) finish(open.last(), StepOutcome.Failed(inherited), at)
        finish(step, stepOutcome, at)
    }

    private fun outcomeOf(step: OpenStep, outcome: CommandOutcome): StepOutcome = when (outcome) {
        is CommandOutcome.Completed -> StepOutcome.Passed
        // The three commands Orchestra skips are a runFlow or runScript whose `when` is false, and a repeat whose
        // condition is false before the first pass.
        is CommandOutcome.Skipped -> StepOutcome.Skipped("The command's condition was not met")
        is CommandOutcome.Warned -> StepOutcome.Warned(
            step.warning?.let { failures.of(it) }
                ?: InternalError(FailureCodes.INTERNAL_ERROR, "The command was warned, and no failure was reported for it"),
        )
        is CommandOutcome.Failed -> StepOutcome.Failed(failures.of(outcome.error))
    }

    private fun finish(step: OpenStep, outcome: StepOutcome, at: Instant) {
        announce(step)
        open.remove(step)
        val failure = when (outcome) {
            is StepOutcome.Failed -> outcome.failure
            is StepOutcome.Warned -> outcome.failure
            else -> null
        }
        if (outcome is StepOutcome.Failed && step.parentId == null && firstTopLevelFailure == null) firstTopLevelFailure = failure
        events.sendBlocking(StepFinished(flowId, step.id, outcome, failure, step.consoleOutput.toList(), at))
    }

    /** Sends the step's `StepStarted` unless it was sent, after those of the steps it is inside. */
    private fun announce(step: OpenStep, description: String = step.info.description) {
        if (step.announced) return
        startFlow()
        open.takeWhile { it !== step }.forEach { announce(it) }
        step.announced = true
        val info = step.info
        events.sendBlocking(StepStarted(flowId, step.id, step.parentId, info.id, info.name, description, info.file, info.startLine, step.startedAt))
        step.screenshots.forEach { announceScreenshot(step.id, it) }
        step.screenshots.clear()
    }

    private fun announceScreenshot(stepId: Int, relativePath: String) {
        if (announcedFiles.add(relativePath)) {
            events.sendBlocking(ArtifactWritten(flowId, stepId, ArtifactKind.SCREENSHOT, relativePath))
        }
    }

    /**
     * The lines of [lines] that were not there the last time a list for a command equal to [command] was
     * seen. A list shorter than before was written back from an older copy, which a `repeat` does with its
     * own once per pass: it brings nothing new, and the lines after it are counted from its length.
     */
    private fun newConsoleLines(command: MaestroCommand, lines: List<String>): List<String> {
        val seen = minOf(consoleLinesSeen[command] ?: 0, lines.size)
        consoleLinesSeen[command] = lines.size
        return lines.drop(seen)
    }
}
