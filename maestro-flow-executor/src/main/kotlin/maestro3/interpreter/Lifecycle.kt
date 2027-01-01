@file:Suppress("MatchingDeclarationName") // The file is named for what it does, as the design's file layout names it.

package maestro.flowexecutor.maestro3.interpreter

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.CommandIds
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.commands.Evaluated
import maestro.flowexecutor.maestro3.commands.Evaluator
import maestro.flowexecutor.maestro3.commands.LoadedFlow
import maestro.flowexecutor.maestro3.commands.Scripts
import maestro.flowexecutor.maestro3.commands.flowName

/**
 * Executes a loaded flow from its first event to its last: the starting scope, `FlowStarted`, the commands,
 * what is stopped and checked after them, the manifest and `FlowFinished`.
 *
 * Not built yet: the caps on what comes after the commands, and a cancel.
 */
internal class Interpreter(
    private val device: StepDevice,
    private val scripts: Scripts,
    private val artifacts: ArtifactSink,
    private val events: Events,
    private val caps: Caps,
) {
    private val evaluator = Evaluator(scripts)

    /**
     * What the flow left open is stopped and the app is asked about a crash whatever came before, a starting
     * scope that could not be built included. A flow with no starting scope has no app to ask about, so that
     * check is not made.
     *
     * The flow's failure is a crash before anything else: the one the check found, which has the platform's
     * report and carries the first failure of a step as the failure it explains, and else the one a step ran
     * into. With no crash it is the first failure in the order things happened.
     *
     * @param baseEnv the variables the executor sets.
     * @return the result `FlowFinished` carried.
     */
    suspend fun execute(loaded: LoadedFlow, options: FlowOptions, baseEnv: Map<String, String>): FlowExecutionResult {
        val flow = loaded.flow
        val scope = scriptCall { startingScope(flow, options, baseEnv, evaluator) }
        val steps = StepExecutor(device, evaluator, scripts, artifacts, events, loaded.subflows, currentCoroutineContext().job, caps)
        val ofSteps = when (scope) {
            is Evaluated.Bad -> scope.failure
            is Evaluated.Ok -> {
                events.flowStarted(flowName(flow.header), flow.header.tags, scope.value.appId.value)
                when (val outcome = steps.executeFlowBody(flow, CommandIds::inFlow, scope.value, parentStepId = null, headerEnvInScope = true)) {
                    is StepOutcome.Failed -> outcome.failure
                    is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> null
                }
            }
        }
        device.stopOpen()
        val found = when (scope) {
            is Evaluated.Bad -> null
            is Evaluated.Ok -> device.crash(scope.value.appId)
        }
        val failure = found?.copy(stepFailure = ofSteps) ?: steps.crashed ?: ofSteps
        val result = FlowExecutionResult(verdictOf(failure), failure, artifacts.finish())
        events.flowFinished(result)
        return result
    }
}

/** The verdict [failure] decides, by the contract's table. No failure is a pass. */
internal fun verdictOf(failure: Failure?): Verdict = when (failure) {
    null -> Verdict.Passed
    is ExpectationFailed, is AppCrashed, is FlowInvalid, is ScriptFailed -> Verdict.Failed
    is DeviceUnavailable, is InternalError -> Verdict.Errored
    is Cancelled -> Verdict.Cancelled
}
