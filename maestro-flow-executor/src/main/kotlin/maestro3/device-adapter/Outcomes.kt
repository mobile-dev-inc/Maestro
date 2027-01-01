package maestro.flowexecutor.maestro3.deviceadapter

import dev.mobile.devicecore.prototype.api.Absent
import dev.mobile.devicecore.prototype.api.ActionEvidence
import dev.mobile.devicecore.prototype.api.ElementEvidence
import dev.mobile.devicecore.prototype.api.Outcome
import dev.mobile.devicecore.prototype.api.Resolution
import dev.mobile.devicecore.prototype.api.State
import dev.mobile.devicecore.prototype.api.StateEvidence
import dev.mobile.devicecore.prototype.api.StateOutcome
import dev.mobile.devicecore.prototype.api.Still
import dev.mobile.devicecore.prototype.api.Visible
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes

/**
 * What an act's answer from device-core means for its step.
 *
 * @param blocked what to say of an act device-core answers as blocked, before what device-core says of it. An
 * act that names no element, such as typing, looked for none, and says so in its own words.
 */
internal fun outcomeOf(
    action: ActionEvidence,
    blocked: String = "${action.target} was found and could not be acted on",
): StepOutcome =
    when (val outcome = action.outcome) {
        is Outcome.Acted -> StepOutcome.Passed
        is Outcome.Absent -> expectationFailed(
            Maestro3FailureCodes.ELEMENT_NOT_FOUND,
            "${action.target} was not found within ${outcome.capMs} ms",
        )
        is Outcome.Blocked -> expectationFailed(
            Maestro3FailureCodes.ELEMENT_BLOCKED,
            blocked + outcome.detail?.let { ": $it" }.orEmpty(),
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
            Visible -> expectationFailed(Maestro3FailureCodes.ELEMENT_NOT_FOUND, notReached(state.seen, "visible", outcome.capMs))
            Still -> expectationFailed(Maestro3FailureCodes.ELEMENT_NOT_FOUND, notReached(state.seen, "still", outcome.capMs))
        }
        is StateOutcome.Unavailable -> expectationFailed(
            Maestro3FailureCodes.SCREEN_UNREADABLE,
            "The screen could not be read: ${outcome.reason}",
        )
    }

/**
 * Why a wait for an element to be [asked] timed out, from what its last look saw. A wait that found the element
 * and one that found nothing both time out, and only the last look tells them apart.
 */
private fun notReached(lastLook: ElementEvidence, asked: String, capMs: Long): String =
    when (val saw = lastLook.resolution) {
        is Resolution.Absent -> "${lastLook.target} was not found within $capMs ms"
        is Resolution.Resolved -> "${lastLook.target} was found, but was not $asked within $capMs ms"
        is Resolution.Ambiguous ->
            "${saw.count} elements matched ${lastLook.target} after $capMs ms, and the selector has to name one"
        is Resolution.Unavailable -> "${lastLook.target} could not be looked for within $capMs ms: ${saw.reason}"
    }

private fun expectationFailed(code: String, message: String): StepOutcome =
    StepOutcome.Failed(ExpectationFailed(code, message))
