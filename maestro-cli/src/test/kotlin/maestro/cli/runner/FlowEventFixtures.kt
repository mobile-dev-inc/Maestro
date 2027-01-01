package maestro.cli.runner

import maestro.flowexecutor.contract.CommandInfo
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.utils.artifacts.ArtifactManifest
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Instant

/** Flows and events as an executor gives them, for the tests of the listeners. Times count up from [T0] in milliseconds. */
internal object FlowEventFixtures {

    val T0: Instant = Instant.parse("2026-01-01T00:00:00Z")
    private val FILE: Path = Paths.get("/workspace/flow.yaml")

    fun at(millis: Long): Instant = T0.plusMillis(millis)

    fun command(
        id: String,
        description: String,
        name: String = "tapOn",
        subcommands: List<CommandInfo> = emptyList(),
        subflow: FlowInfo? = null,
    ) = CommandInfo(id, name, description, FILE, startLine = 1, endLine = 1, subcommands = subcommands, subflow = subflow)

    fun flow(
        name: String = "flow",
        commands: List<CommandInfo> = emptyList(),
        onFlowStart: List<CommandInfo> = emptyList(),
        onFlowComplete: List<CommandInfo> = emptyList(),
        properties: Map<String, String> = emptyMap(),
    ) = FlowInfo(
        name = name,
        tags = emptyList(),
        appId = null,
        properties = properties,
        files = emptyList(),
        warnings = emptyList(),
        onFlowStart = onFlowStart,
        commands = commands,
        onFlowComplete = onFlowComplete,
    )

    fun flowStarted(flowId: String = "flow.yaml", name: String = "flow", tags: List<String> = emptyList(), at: Long = 0) =
        FlowStarted(flowId, name, tags, appId = null, startedAt = at(at))

    fun stepStarted(
        stepId: Int,
        commandId: String,
        description: String = "Step $stepId",
        parent: Int? = null,
        flowId: String = "flow.yaml",
        at: Long = 0,
    ) = StepStarted(flowId, stepId, parent, commandId, "tapOn", description, FILE, 1, at(at))

    fun stepFinished(
        stepId: Int,
        outcome: StepOutcome = StepOutcome.Passed,
        consoleOutput: List<String> = emptyList(),
        flowId: String = "flow.yaml",
        at: Long = 0,
    ): StepFinished {
        val failure = when (outcome) {
            is StepOutcome.Failed -> outcome.failure
            is StepOutcome.Warned -> outcome.failure
            else -> null
        }
        return StepFinished(flowId, stepId, outcome, failure, consoleOutput, at(at))
    }

    fun flowFinished(failure: Failure? = null, verdict: Verdict? = null, flowId: String = "flow.yaml", at: Long = 0) =
        FlowFinished(flowId, result(failure, verdict), at(at))

    fun result(failure: Failure? = null, verdict: Verdict? = null) = FlowExecutionResult(
        verdict = verdict ?: if (failure == null) Verdict.Passed else Verdict.Failed,
        failure = failure,
        artifacts = ArtifactManifest(),
    )

    fun assertionFailed(message: String = "Assertion is false: \"Hello\" is visible", detail: String? = null) =
        ExpectationFailed(FailureCodes.EXPECTATION_FAILED, message, detail)

    fun scriptFailed(message: String = "TypeError: Cannot read property 'foo' of undefined") =
        ScriptFailed(FailureCodes.SCRIPT_THREW, message)
}
