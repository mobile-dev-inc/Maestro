package maestro.flowexecutor.maestro3.executor

import com.fasterxml.jackson.databind.ObjectMapper
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.maestro3.interpreter.StepEvidence
import maestro.flowexecutor.maestro3.interpreter.StepEvidenceListener

/**
 * A listener that writes the step trace: one line of JSON for each step that finishes, built from the events
 * and the step's evidence. The executor never registers it. Whoever wants a trace adds it to the listeners it
 * gives `execute`.
 *
 * A line has the step's id as `stepIndex`, `backendId`, the command's name as `command.type`, and a `verdict`.
 * A step that ended with a failure has it as `error`: its code as `type`, and its message.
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

    override suspend fun onStepEvidence(flowId: String, stepId: Int, evidence: StepEvidence) = Unit

    override suspend fun onStepFinished(event: StepFinished) {
        val line = json.createObjectNode()
        line.put("stepIndex", event.stepId)
        line.put("backendId", BACKEND_ID)
        line.putObject("command").put("type", commandOf.remove(event.stepId))
        line.put("verdict", if (event.failure == null) "PASS" else "FAIL")
        event.failure?.let { line.putObject("error").put("type", it.code).put("message", it.message) }
        sink.append(json.writeValueAsString(line)).append('\n')
    }

    private companion object {
        const val BACKEND_ID = "maestro3"
    }
}
