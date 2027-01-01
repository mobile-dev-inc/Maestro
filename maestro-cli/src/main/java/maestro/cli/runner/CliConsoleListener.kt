package maestro.cli.runner

import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import org.slf4j.LoggerFactory

/** Writes one log line when a command starts and one when it ends, so `maestro.log` shows how far a flow got. */
class CliConsoleListener : FlowListener {

    private val logger = LoggerFactory.getLogger(CliConsoleListener::class.java)
    private val descriptions = HashMap<Pair<String, Int>, String>()

    override suspend fun onStepStarted(event: StepStarted) {
        descriptions[event.flowId to event.stepId] = event.description
        logger.info("${event.description} RUNNING")
    }

    override suspend fun onStepFinished(event: StepFinished) {
        val description = descriptions.remove(event.flowId to event.stepId) ?: return
        val word = when (event.outcome) {
            is StepOutcome.Passed -> "COMPLETED"
            is StepOutcome.Failed -> "FAILED"
            is StepOutcome.Skipped -> "SKIPPED"
            is StepOutcome.Warned -> "WARNED"
        }
        logger.info("$description $word")
    }
}
