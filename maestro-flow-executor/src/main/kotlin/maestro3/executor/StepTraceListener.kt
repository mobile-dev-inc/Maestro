package maestro.flowexecutor.maestro3.executor

import com.fasterxml.jackson.databind.ObjectMapper
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.maestro3.interpreter.StepEvidence
import maestro.flowexecutor.maestro3.interpreter.StepEvidenceListener

/**
 * A listener that writes the step trace: one line of JSON for each step that finishes, built from the events
 * and the step's evidence. The executor never registers it. Whoever wants a trace adds it to the listeners it
 * gives `execute`.
 *
 * A line has the step's id as `stepIndex`, `backendId`, the command's name as `command.type`, and a `verdict`:
 * `PASS`, `FAIL` or `ERROR`. These fields are the validation harness's trace schema, less the ones an event
 * cannot give: the selector as the flow wrote it, and the element's text, id and index.
 * A step that chose an element has it as `chosenElement`: its bounds, and as `centerX` and `centerY` where the
 * tap landed, or the middle of the bounds for a step that did not tap, all in pixels.
 * A step that ended with a failure, a warned one included, has it as `error`: its code as `type`, and its message.
 *
 * @param sink where the lines go. The caller opens it and closes it.
 */
fun stepTraceListener(sink: Appendable): FlowListener = StepTraceListener(sink)

private class StepTraceListener(private val sink: Appendable) : FlowListener, StepEvidenceListener {
    private val json = ObjectMapper()

    /** The command's name of each step that is open. */
    private val commandOf = mutableMapOf<Int, String>()

    override suspend fun onStepStarted(event: StepStarted) {
        commandOf[event.stepId] = event.name
    }

    /** The evidence of each step that is about to finish. It is given just before the step's `StepFinished`. */
    private val evidenceOf = mutableMapOf<Int, StepEvidence>()

    override suspend fun onStepEvidence(flowId: String, stepId: Int, evidence: StepEvidence) {
        evidenceOf[stepId] = evidence
    }

    override suspend fun onStepFinished(event: StepFinished) {
        val line = json.createObjectNode()
        line.put("stepIndex", event.stepId)
        line.put("backendId", BACKEND_ID)
        line.putObject("command").put("type", commandOf.remove(event.stepId))
        line.put("verdict", traceVerdict(event.outcome))
        val element = evidenceOf.remove(event.stepId)?.element
        if (element != null) {
            val bounds = element.bounds
            line.putObject("chosenElement")
                .put("x", bounds.x)
                .put("y", bounds.y)
                .put("width", bounds.width)
                .put("height", bounds.height)
                .put("centerX", element.tapPoint?.x ?: (bounds.x + bounds.width / 2))
                .put("centerY", element.tapPoint?.y ?: (bounds.y + bounds.height / 2))
        }
        event.failure?.let { line.putObject("error").put("type", it.code).put("message", it.message) }
        sink.append(json.writeValueAsString(line)).append('\n')
    }

    /**
     * The flow goes on after a step that was skipped or ended with a warning, so each is a `PASS`. A failure
     * that is not the app's doing, a device that is gone or a throw inside Maestro, is an `ERROR`.
     */
    private fun traceVerdict(outcome: StepOutcome): String = when (outcome) {
        is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> "PASS"
        is StepOutcome.Failed -> when (outcome.failure) {
            is DeviceUnavailable, is InternalError -> "ERROR"
            is ExpectationFailed, is AppCrashed, is FlowInvalid, is ScriptFailed, is Cancelled -> "FAIL"
        }
    }

    private companion object {
        const val BACKEND_ID = "maestro3"
    }
}
