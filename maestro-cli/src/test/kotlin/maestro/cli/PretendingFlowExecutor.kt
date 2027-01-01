package maestro.cli

import maestro.Maestro
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowExecutor
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import maestro.flowexecutor.maestro2.Maestro2FlowExecutor
import maestro.utils.artifacts.ArtifactManifest
import java.time.Instant

/** Reads flows as Maestro 2 does. Executing one reports each top-level command as a step and touches no device. */
internal class PretendingFlowExecutor : FlowExecutor<Maestro> {
    private val reader = Maestro2FlowExecutor()
    val executed = mutableListOf<Pair<FlowFile, FlowOptions>>()

    /** The names of the flows whose last command fails. */
    var failing = emptySet<String>()

    /** Called in the middle of each execution, after the flow has started and before its commands. */
    var whileExecuting: suspend () -> Unit = {}

    override fun readFlow(flowFile: FlowFile): FlowInfo = reader.readFlow(flowFile)

    override suspend fun execute(
        flowFile: FlowFile,
        device: Maestro,
        options: FlowOptions,
        listeners: List<FlowListener>,
    ): FlowExecutionResult {
        executed += flowFile to options
        val flow = readFlow(flowFile)
        val failure = ExpectationFailed(FailureCodes.EXPECTATION_FAILED, "Assertion is false: ${flow.name} works", "Check the screen")
            .takeIf { flow.name in failing }
        listeners.forEach { it.onFlowStarted(FlowStarted(flowFile.id, flow.name, flow.tags, flow.appId, Instant.now())) }
        whileExecuting()
        flow.commands.forEachIndexed { index, command ->
            val outcome = if (failure != null && index == flow.commands.lastIndex) StepOutcome.Failed(failure) else StepOutcome.Passed
            val started = StepStarted(flowFile.id, index, null, command.id, command.name, command.description, command.file, command.startLine, Instant.now())
            listeners.forEach { it.onStepStarted(started) }
            val finished = StepFinished(flowFile.id, index, outcome, failure.takeIf { outcome is StepOutcome.Failed }, emptyList(), Instant.now())
            listeners.forEach { it.onStepFinished(finished) }
        }
        val result = FlowExecutionResult(if (failure == null) Verdict.Passed else Verdict.Failed, failure, ArtifactManifest())
        listeners.forEach { it.onFlowFinished(FlowFinished(flowFile.id, result, Instant.now())) }
        return result
    }
}
