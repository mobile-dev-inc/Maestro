package maestro.cli.runner

import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome

/**
 * Whether this is the failure of a command that did not get what it expected: an assertion that is false, an
 * element that is not there, a command that cannot be executed as written. `maestro test` shows such a
 * failure on the command and prints its message. Anything else, such as a script that threw or a device
 * that went away, ends the flow without a command to show it on.
 */
internal val Failure.isCommandFailure: Boolean
    get() = this is ExpectationFailed || this is FlowInvalid

/**
 * The failed steps of one flow's execution, and from them the words `maestro test` has for a flow that did
 * not pass. A listener gives it every [StepFinished] of the flow.
 */
internal class CommandFailures {

    private val failures = mutableListOf<Failure>()

    fun record(event: StepFinished) {
        (event.outcome as? StepOutcome.Failed)?.let { failures += it.failure }
    }

    /**
     * The failure of the last command that failed as a command (see [isCommandFailure]). A flow can pass
     * and still have one: a command that failed inside a `retry` whose later attempt passed.
     */
    val lastCommandFailure: Failure?
        get() = failures.lastOrNull { it.isCommandFailure }

    /**
     * The message shown beside a failed flow in the list of a suite's flows, or null when none is shown.
     *
     * It is the message of the last command that failed as a command. There is none when the flow did not
     * end at a command: the app crashed, the device went away, or something failed that no step reported.
     */
    fun messageBesideFlow(result: FlowExecutionResult): String? {
        val failure = result.failure ?: return null
        return if (endedOutsideCommands(failure)) null else lastCommandFailure?.message
    }

    /**
     * The failure message of a flow in a report, or null for a flow that passed.
     *
     * A flow that did not end at a command reports the message of what ended it. A flow that ended at a
     * command reports the message of the last command that failed as a command, and "Unknown error" when the
     * only commands that failed did so for another reason, such as a script that threw.
     */
    fun messageInReport(result: FlowExecutionResult): String? {
        val failure = result.failure ?: return null
        return if (endedOutsideCommands(failure)) failure.message else lastCommandFailure?.message ?: UNKNOWN_ERROR
    }

    private fun endedOutsideCommands(failure: Failure): Boolean =
        failure is AppCrashed || failure is DeviceUnavailable || failure is Cancelled || failure !in failures

    private companion object {
        const val UNKNOWN_ERROR = "Unknown error"
    }
}
