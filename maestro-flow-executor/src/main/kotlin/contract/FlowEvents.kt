package maestro.flowexecutor.contract

import maestro.utils.artifacts.ArtifactKind
import java.nio.file.Path
import java.time.Instant

/**
 * The version of the event schema: the five events and every type they carry. It stays 1 until version 1 has
 * been released. From then on it increases whenever the schema changes.
 *
 * A test in this module compares the schema to a golden file, so a change to the schema fails the build
 * until the golden file is updated. Nothing checks the version as well. The test's failure message says when
 * to increase it.
 */
const val FLOW_EVENT_SCHEMA_VERSION = 1

/**
 * What an executor tells its listeners during an execution. See [FlowListener] for the rules events follow.
 *
 * An event is plain data: it holds no command object, no exception and no device class.
 */
sealed interface FlowEvent {
    /** The id of the flow being executed (see [FlowFile.id]). A runner forwards events from many flows to one listener. */
    val flowId: String
}

/**
 * The flow loaded and its execution is starting. It does not fire for a flow that does not load.
 *
 * @property name the flow's name.
 * @property tags the flow's tags.
 * @property appId the app under test, evaluated. Null when neither the flow nor the options name one.
 * @property startedAt when the execution started.
 */
data class FlowStarted(
    override val flowId: String,
    val name: String,
    val tags: List<String>,
    val appId: String?,
    val startedAt: Instant,
) : FlowEvent

/**
 * A step is starting. A step is one occurrence of a command during an execution.
 *
 * The event carries the command's file and line, so a listener that only sees events does not have to call
 * [FlowExecutor.readFlow].
 *
 * @property stepId the step's id. The first step of an execution has the id 0, and each step after it has
 * the id of the step before plus one. A step id is unique within one execution only.
 * @property parentStepId the id of the step this one executes inside. Null for a top-level step. A command
 * that holds other commands, such as a loop, a retry or a command that runs a subflow file, gets one step
 * each time it executes, and that step is the parent of the steps inside it. So a step's parent is always a
 * step of the command its own command is written inside ([CommandIds.parentOf]), and never a step of its own
 * command. A pass of a loop and an attempt of a retry get no step. A hook is a list, not a command, so it
 * gets no step: a command of a top-level hook has a null parent, and a command of a subflow's hook has the
 * step of the command that runs the subflow as its parent.
 * @property commandId the id of the command this step is an occurrence of, equal to [CommandInfo.id] for
 * that command. A command has one step each time it executes: a command inside a loop gets a new step on
 * every pass, and one inside a retry on every attempt. A command that is skipped, such as one whose condition
 * does not hold, also gets one step, which finishes [StepOutcome.Skipped], and the commands it holds get none.
 * @property name the command's name, such as `tapOn`.
 * @property description the command described with values filled in. If evaluating it fails, this is the
 * description as written, and the step's [StepFinished] follows at once.
 * @property file the file the command is written in.
 * @property startLine the command's first line in [file]. The first line of a file is line 1.
 * @property startedAt when the step started.
 */
data class StepStarted(
    override val flowId: String,
    val stepId: Int,
    val parentStepId: Int?,
    val commandId: String,
    val name: String,
    val description: String,
    val file: Path,
    val startLine: Int,
    val startedAt: Instant,
) : FlowEvent

/**
 * A step ended. Every [StepStarted] is followed by exactly one of these with the same [stepId], including
 * after a cancel.
 *
 * Three outcomes are fixed. A step that was open when the caller cancelled the flow finishes
 * [StepOutcome.Failed] with a [Cancelled] failure. A loop, retry or subflow step that fails because a step
 * inside it failed finishes [StepOutcome.Failed] with that step's failure, unless its own command was told to
 * carry on after a failure (in Maestro's flow syntax, a command marked optional): then it finishes
 * [StepOutcome.Warned] with that failure, and the flow carries on. And a step inside a retry whose
 * command fails finishes [StepOutcome.Failed], with its failure and the usual try at a screenshot, even when
 * a later attempt passes: the retry's step then finishes [StepOutcome.Passed].
 *
 * So a `Failed` step can appear in a flow whose verdict is `Passed`. Only the result's verdict
 * ([FlowExecutionResult.verdict]) says whether the flow failed.
 *
 * [StepOutcome.Warned] always means the same: the command failed and the flow was told to carry on, so later
 * commands execute and the flow can still pass.
 *
 * The event carries no files. A failure screenshot or hierarchy, when the executor captured one, is an
 * [ArtifactWritten] with the step's id.
 *
 * @property stepId the id of the step that ended.
 * @property outcome how the step ended.
 * @property failure the outcome's failure when [outcome] is [StepOutcome.Warned] or [StepOutcome.Failed].
 * Null otherwise.
 * @property consoleOutput what the step printed, one entry per line. Empty when it printed nothing.
 * @property finishedAt when the step ended.
 */
data class StepFinished(
    override val flowId: String,
    val stepId: Int,
    val outcome: StepOutcome,
    val failure: Failure?,
    val consoleOutput: List<String>,
    val finishedAt: Instant,
) : FlowEvent

/**
 * The executor wrote a file. One of these fires for every file the manifest lists
 * ([FlowExecutionResult.artifacts]), once the file is complete and before [FlowFinished].
 *
 * This is where a file's step is. The manifest folds the files of many steps into one entry, a folder with a
 * count, so it cannot say which step a file belongs to. Such an entry lists every file under its folder, and
 * each of those files gets its own event.
 *
 * When a step finishes [StepOutcome.Failed], other than cancelled, or [StepOutcome.Warned], the executor tries
 * to capture a screenshot. If it gets one, the manifest lists it and one of these announces it, with the kind
 * [ArtifactKind.SCREENSHOT] and that step's id. The executor may skip commands that never touch the device,
 * such as configuration and defining variables. If the capture fails, the outcome is still reported and
 * nothing is listed. Nothing is captured for a cancelled step.
 *
 * @property stepId the id of the step the file belongs to, or null for a file that belongs to the whole
 * execution.
 * @property kind what the file is.
 * @property relativePath where the file is, relative to [FlowOptions.outputDir].
 */
data class ArtifactWritten(
    override val flowId: String,
    val stepId: Int?,
    val kind: ArtifactKind,
    val relativePath: String,
) : FlowEvent

/**
 * The execution ended. It always fires, and it is the last event: after a pass, after a failure, for a flow
 * that does not load, and after a cancel.
 *
 * `manifest.json` is on disk in [FlowOptions.outputDir], complete, before this is sent. A listener may read it
 * from there.
 *
 * @property result the result [FlowExecutor.execute] returns, or would have returned before rethrowing a
 * cancellation.
 * @property finishedAt when the execution ended.
 */
data class FlowFinished(
    override val flowId: String,
    val result: FlowExecutionResult,
    val finishedAt: Instant,
) : FlowEvent
