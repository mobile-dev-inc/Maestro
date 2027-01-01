package maestro.flowexecutor.maestro3.interpreter

/**
 * What a step found on the screen, as plain data. It is here, with the names proposed for the contract, until
 * the contract's `StepFinished` carries it.
 *
 * @property element the element acted on, or null when none was chosen.
 * @property waitedMs how long the step waited for the element.
 * @property notFoundReason why no element was chosen, such as "no element matched".
 */
internal data class StepEvidence(val element: ElementEvidence?, val waitedMs: Long, val notFoundReason: String?)

/**
 * The element a step acted on. A flag is null when it could not be measured.
 *
 * @property tapPoint where the tap landed, or null when the step did not tap.
 */
internal data class ElementEvidence(
    val bounds: Bounds,
    val tapPoint: Point?,
    val attached: Boolean?,
    val visible: Boolean?,
    val enabled: Boolean?,
    val hittable: Boolean?,
    val stable: Boolean?,
)

/** A rectangle on the screen, in pixels. */
internal data class Bounds(val x: Int, val y: Int, val width: Int, val height: Int)

/** A place on the screen, in pixels. */
internal data class Point(val x: Int, val y: Int)

/**
 * How a listener receives a step's evidence until `StepFinished` carries it. It is internal so that nothing
 * outside this module builds on it.
 */
internal interface StepEvidenceListener {
    /** Called for a step that has evidence, before that step's `StepFinished`. */
    suspend fun onStepEvidence(flowId: String, stepId: Int, evidence: StepEvidence)
}
