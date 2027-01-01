package maestro.flowexecutor.conformance

import kotlinx.coroutines.yield
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.FlowEvent
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepStarted
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A listener that keeps every event it receives, in the order received. The conformance suite reads
 * executions through it, and an executor's own tests can use it too.
 *
 * Every method suspends before it records, as a listener that writes to a file or a socket would. A
 * suspending call made from a cancelled coroutine is cancelled before it does anything, so an executor that
 * sends its last events from the cancelled coroutine as it is loses them here.
 */
class RecordingFlowListener : FlowListener {

    private val recorded = CopyOnWriteArrayList<FlowEvent>()

    /** The events received so far. It is safe to read while an execution is still sending events. */
    val events: List<FlowEvent>
        get() = recorded.toList()

    private suspend fun record(event: FlowEvent) {
        yield()
        recorded += event
    }

    override suspend fun onFlowStarted(event: FlowStarted) {
        record(event)
    }

    override suspend fun onStepStarted(event: StepStarted) {
        record(event)
    }

    override suspend fun onStepFinished(event: StepFinished) {
        record(event)
    }

    override suspend fun onArtifactWritten(event: ArtifactWritten) {
        record(event)
    }

    override suspend fun onFlowFinished(event: FlowFinished) {
        record(event)
    }
}
