package maestro.flowexecutor.maestro3.deviceadapter

import dev.mobile.devicecore.prototype.api.Absent
import dev.mobile.devicecore.prototype.api.ActionEvidence
import dev.mobile.devicecore.prototype.api.Outcome
import dev.mobile.devicecore.prototype.api.State
import dev.mobile.devicecore.prototype.api.StateEvidence
import dev.mobile.devicecore.prototype.api.StateOutcome
import dev.mobile.devicecore.prototype.api.Still
import dev.mobile.devicecore.prototype.api.Visible
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes

/** What an act's answer from device-core means for its step. */
internal fun outcomeOf(action: ActionEvidence): StepOutcome =
    when (val outcome = action.outcome) {
        is Outcome.Acted -> StepOutcome.Passed
        is Outcome.Absent -> expectationFailed(
            Maestro3FailureCodes.ELEMENT_NOT_FOUND,
            "${action.target} was not found within ${outcome.capMs} ms",
        )
        is Outcome.Blocked -> expectationFailed(
            Maestro3FailureCodes.ELEMENT_BLOCKED,
            "${action.target} was found and could not be acted on" + outcome.detail?.let { ": $it" }.orEmpty(),
        )
        is Outcome.Unavailable -> expectationFailed(
            Maestro3FailureCodes.SCREEN_UNREADABLE,
            "The screen could not be read: ${outcome.reason}",
        )
    }

/**
 * What a wait's answer from device-core means for its step.
 *
 * @param waitedFor the state the wait was for. A wait for an element to be gone that timed out found the
 * element, so it has its own code.
 */
internal fun outcomeOf(state: StateEvidence, waitedFor: State): StepOutcome =
    when (val outcome = state.outcome) {
        is StateOutcome.Reached -> StepOutcome.Passed
        is StateOutcome.TimedOut -> when (waitedFor) {
            Absent -> expectationFailed(
                Maestro3FailureCodes.ELEMENT_STILL_VISIBLE,
                "${state.seen.target} was still on screen after ${outcome.capMs} ms",
            )
            Visible, Still -> expectationFailed(
                Maestro3FailureCodes.ELEMENT_NOT_FOUND,
                "${state.seen.target} was not found within ${outcome.capMs} ms",
            )
        }
        is StateOutcome.Unavailable -> expectationFailed(
            Maestro3FailureCodes.SCREEN_UNREADABLE,
            "The screen could not be read: ${outcome.reason}",
        )
    }

private fun expectationFailed(code: String, message: String): StepOutcome =
    StepOutcome.Failed(ExpectationFailed(code, message))
