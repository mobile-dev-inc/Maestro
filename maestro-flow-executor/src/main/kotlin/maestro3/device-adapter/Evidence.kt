package maestro.flowexecutor.maestro3.deviceadapter

import dev.mobile.devicecore.prototype.api.ActionEvidence
import dev.mobile.devicecore.prototype.api.Actionability
import dev.mobile.devicecore.prototype.api.EvidenceSource
import dev.mobile.devicecore.prototype.api.Outcome
import dev.mobile.devicecore.prototype.api.Resolution
import dev.mobile.devicecore.prototype.api.SelectorEvidence
import dev.mobile.devicecore.prototype.api.Signal
import dev.mobile.devicecore.prototype.api.StateEvidence
import maestro.flowexecutor.maestro3.interpreter.Bounds
import maestro.flowexecutor.maestro3.interpreter.ElementEvidence
import maestro.flowexecutor.maestro3.interpreter.Point
import maestro.flowexecutor.maestro3.interpreter.StepEvidence

/**
 * What an act on an element found on the screen, from what device-core reports of the act.
 *
 * @param pixels turns device-core's coordinates into pixels, or null when that cannot be done. The element has
 * to have bounds in pixels, so there is none without it.
 */
internal fun stepEvidence(action: ActionEvidence, pixels: Pixels?): StepEvidence =
    StepEvidence(
        element = pixels?.let {
            action.actedOn?.let { box ->
                elementEvidence(pixels.bounds(box), tapPoint = action.injectPoint?.let(pixels::point), action.actionability)
            }
        },
        waitedMs = action.waitedMs,
        notFoundReason = when (val outcome = action.outcome) {
            is Outcome.Absent -> notFoundReason(outcome.selector)
            is Outcome.Blocked -> blockedReason(outcome.detail, action.actionability)
            is Outcome.Acted, is Outcome.Unavailable -> null
        },
    )

/**
 * What a wait's last look saw, from what device-core reports of the wait. The element is there when device-core
 * gives its bounds, whether the wait was for it to be there or to be gone. A wait taps nothing.
 *
 * @param pixels as for an act.
 */
internal fun stepEvidence(state: StateEvidence, pixels: Pixels?): StepEvidence =
    StepEvidence(
        element = pixels?.let {
            state.seen.bounds.value?.let { box ->
                elementEvidence(pixels.bounds(box), tapPoint = null, state.seen.actionability)
            }
        },
        waitedMs = state.waitedMs,
        notFoundReason = when (val lastLook = state.seen.resolution) {
            is Resolution.Absent -> notFoundReason(lastLook.selector)
            is Resolution.Ambiguous -> "${lastLook.count} elements matched, and the selector has to name one"
            is Resolution.Resolved, is Resolution.Unavailable -> null
        },
    )

private fun elementEvidence(bounds: Bounds, tapPoint: Point?, flags: Actionability): ElementEvidence =
    ElementEvidence(
        bounds = bounds,
        tapPoint = tapPoint,
        attached = flags.attached.measured(),
        visible = flags.visible.measured(),
        enabled = flags.enabled.measured(),
        hittable = flags.hittable.measured(),
        stable = flags.stable.measured(),
    )

/** The flag's value, or null when device-core could not measure it. */
private fun Signal.measured(): Boolean? =
    when (source) {
        EvidenceSource.MEASURED, EvidenceSource.INFERRED -> value
        EvidenceSource.UNAVAILABLE -> null
    }

/** Why no element was chosen. [searched] is what device-core says of the selector, which it does not always say. */
private fun notFoundReason(searched: SelectorEvidence?): String {
    val missing = searched?.missing()
    return when {
        searched == null -> "no element was found"
        missing != null -> "no element matched ${missing.selector}"
        else -> "an element matched, but it was not in the state asked for before the wait ran out"
    }
}

/**
 * Why an element that was found was not acted on. device-core gives a blocked act's flags and, today, no bounds,
 * so the flags it read as false are named here, where they are not lost with the element. [detail] is what
 * device-core says blocked the act, which it does not always say.
 */
private fun blockedReason(detail: String?, flags: Actionability): String {
    val readFalse = listOf(
        "attached" to flags.attached,
        "visible" to flags.visible,
        "enabled" to flags.enabled,
        "hittable" to flags.hittable,
        "still" to flags.stable,
    ).filter { (_, flag) -> flag.measured() == false }.map { (name, _) -> "not $name" }
    val found = when {
        readFalse.isEmpty() -> "an element was found and could not be acted on"
        else -> "an element was found, but it was ${readFalse.joinToString(" and ")}"
    }
    return found + detail?.let { ": $it" }.orEmpty()
}
