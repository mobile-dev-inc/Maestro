package maestro.flowexecutor.maestro3.executor

import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.maestro3.interpreter.StepEvidence
import maestro.flowexecutor.maestro3.interpreter.StepEvidenceListener

/**
 * A listener that writes the step trace: one line of JSON for each step that finishes, built from the events
 * and the step's evidence. The executor never registers it. Whoever wants a trace adds it to the listeners it
 * gives `execute`.
 *
 * Not built yet: it writes nothing.
 *
 * @param sink where the lines go. The caller opens it and closes it.
 */
fun stepTraceListener(sink: Appendable): FlowListener = StepTraceListener(sink)

@Suppress("UnusedPrivateProperty") // Not built yet. The constructor is the class's final one.
private class StepTraceListener(private val sink: Appendable) : FlowListener, StepEvidenceListener {

    override suspend fun onStepEvidence(flowId: String, stepId: Int, evidence: StepEvidence) = Unit
}
