package maestro.flowexecutor.maestro3.deviceadapter

import dev.mobile.devicecore.prototype.api.ActionEvidence
import dev.mobile.devicecore.prototype.api.EvidenceSource
import dev.mobile.devicecore.prototype.api.Outcome
import dev.mobile.devicecore.prototype.api.SelectorEvidence
import dev.mobile.devicecore.prototype.api.Signal
import maestro.flowexecutor.maestro3.interpreter.Bounds
import maestro.flowexecutor.maestro3.interpreter.ElementEvidence
import maestro.flowexecutor.maestro3.interpreter.Point
import maestro.flowexecutor.maestro3.interpreter.StepEvidence

/** What an act on an element found on the screen, from what device-core reports of the act. */
internal fun stepEvidence(action: ActionEvidence): StepEvidence =
    StepEvidence(
        element = action.actedOn?.let { box ->
            ElementEvidence(
                bounds = Bounds(x = box.x, y = box.y, width = box.width, height = box.height),
                tapPoint = action.injectPoint?.let { Point(x = it.x, y = it.y) },
                attached = action.actionability.attached.measured(),
                visible = action.actionability.visible.measured(),
                enabled = action.actionability.enabled.measured(),
                hittable = action.actionability.hittable.measured(),
                stable = action.actionability.stable.measured(),
            )
        },
        waitedMs = action.waitedMs,
        notFoundReason = when (val outcome = action.outcome) {
            is Outcome.Absent -> notFoundReason(outcome.selector)
            is Outcome.Acted, is Outcome.Blocked, is Outcome.Unavailable -> null
        },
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
