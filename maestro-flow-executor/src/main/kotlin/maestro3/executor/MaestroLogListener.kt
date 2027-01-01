package maestro.flowexecutor.maestro3.executor

import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.utils.artifacts.ArtifactKind

/**
 * The shipped listener that writes what happened in the flow to the executor's own log, a line for each event.
 * The log is written to the bundle as the last file before the manifest, so it has no line for itself and none
 * for `FlowFinished`, which comes after both.
 *
 * The log is a file of the bundle, which is kept and passed on, so it never holds a value the flow evaluated. A
 * step is named by its id, its command's id and its command's name, and never by its description. A failure is
 * its type and its code, and never its message or its detail. What a script printed is not written, and neither
 * is the path of a file whose name the flow gives.
 *
 * @param log the log of the execution, which whoever ends the execution writes as the Maestro log.
 */
internal class MaestroLogListener(private val log: ExecutionLog) : FlowListener {

    /** The command of each step that is open, as its lines name it. */
    private val commandOf = mutableMapOf<Int, String>()

    override suspend fun onFlowStarted(event: FlowStarted) = log.line("Flow started: ${event.name}")

    override suspend fun onStepStarted(event: StepStarted) {
        val command = "${event.name} ${event.commandId}"
        commandOf[event.stepId] = command
        log.line("Step ${event.stepId} started: $command (${event.file.fileName}:${event.startLine})")
    }

    override suspend fun onStepFinished(event: StepFinished) {
        val ended = when (val outcome = event.outcome) {
            is StepOutcome.Passed -> "passed"
            is StepOutcome.Skipped -> "skipped, ${outcome.reason}"
            is StepOutcome.Warned -> "warned, ${typeAndCode(outcome.failure)}"
            is StepOutcome.Failed -> "failed, ${typeAndCode(outcome.failure)}"
        }
        log.line("Step ${event.stepId} finished: ${commandOf.remove(event.stepId)}: $ended")
    }

    /** A file whose name the flow gives has no path on its line: the name is a value the flow evaluated. */
    override suspend fun onArtifactWritten(event: ArtifactWritten) {
        val ofStep = event.stepId?.let { " for step $it" }.orEmpty()
        val where = if (namedByTheFlow(event.kind)) "under the name the flow gave it" else event.relativePath
        log.line("Wrote ${event.kind.name}$ofStep: $where")
    }
}

/**
 * Whether a file of [kind] has a name the flow gives, as a command's own file does, and so no path in the log.
 * There is no `else`: a kind that is added does not compile until it is put on one side here.
 */
private fun namedByTheFlow(kind: ArtifactKind): Boolean = when (kind) {
    ArtifactKind.TAKE_SCREENSHOT,
    ArtifactKind.SCREENSHOT_DIFF,
    ArtifactKind.START_SCREEN_RECORDING,
    ArtifactKind.AI_ANALYSIS,
    -> true
    ArtifactKind.SCREENSHOT,
    ArtifactKind.SCREEN_RECORDING,
    ArtifactKind.SCREEN_HIERARCHY,
    ArtifactKind.COMMAND_METADATA,
    ArtifactKind.MAESTRO_LOG,
    ArtifactKind.DEVICE_LOG,
    ArtifactKind.CRASH_REPORT,
    ArtifactKind.ANR_REPORT,
    -> false
}

/** A failure as the log has it: its type and its code. Its message and its detail can repeat a value the flow evaluated. */
internal fun typeAndCode(failure: Failure): String {
    val type = when (failure) {
        is ExpectationFailed -> "ExpectationFailed"
        is AppCrashed -> "AppCrashed"
        is FlowInvalid -> "FlowInvalid"
        is ScriptFailed -> "ScriptFailed"
        is DeviceUnavailable -> "DeviceUnavailable"
        is Cancelled -> "Cancelled"
        is InternalError -> "InternalError"
    }
    return "$type ${failure.code}"
}
