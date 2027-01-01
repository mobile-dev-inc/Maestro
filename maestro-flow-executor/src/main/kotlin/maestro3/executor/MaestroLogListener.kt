package maestro.flowexecutor.maestro3.executor

import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepStarted

/**
 * The shipped listener that writes what happened in the flow to the executor's own log, a line for each event.
 * The log is written to the bundle as the last file before the manifest, so it has no line for itself and none
 * for `FlowFinished`, which comes after both.
 *
 * @param log the log of the execution, which whoever ends the execution writes as the Maestro log.
 */
internal class MaestroLogListener(private val log: ExecutionLog) : FlowListener {

    override suspend fun onFlowStarted(event: FlowStarted) = log.line("Flow started: ${event.name}")

    override suspend fun onStepStarted(event: StepStarted) =
        log.line("Step ${event.stepId} started: ${event.description} (${event.file.fileName}:${event.startLine})")
}
