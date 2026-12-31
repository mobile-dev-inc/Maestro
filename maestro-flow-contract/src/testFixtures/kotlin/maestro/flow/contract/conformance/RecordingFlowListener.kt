package maestro.flow.contract.conformance

import maestro.flow.contract.FlowEvent
import maestro.flow.contract.FlowFinished
import maestro.flow.contract.FlowListener
import maestro.flow.contract.FlowStarted
import maestro.flow.contract.OutputWritten
import maestro.flow.contract.StepFinished
import maestro.flow.contract.StepStarted
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A listener that keeps every event it receives, in the order received. The conformance suite reads
 * executions through it, and an executor's own tests can use it too.
 */
class RecordingFlowListener : FlowListener {

    private val recorded = CopyOnWriteArrayList<FlowEvent>()

    /** The events received so far. It is safe to read while an execution is still sending events. */
    val events: List<FlowEvent>
        get() = recorded.toList()

    override suspend fun onFlowStarted(event: FlowStarted) {
        recorded += event
    }

    override suspend fun onStepStarted(event: StepStarted) {
        recorded += event
    }

    override suspend fun onStepFinished(event: StepFinished) {
        recorded += event
    }

    override suspend fun onOutputWritten(event: OutputWritten) {
        recorded += event
    }

    override suspend fun onFlowFinished(event: FlowFinished) {
        recorded += event
    }
}
