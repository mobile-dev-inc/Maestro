@file:Suppress("MatchingDeclarationName") // The file is named for what it does, as the design's file layout names it.

package maestro.flowexecutor.maestro3.interpreter

import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.CommandIds
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.commands.Evaluated
import maestro.flowexecutor.maestro3.commands.Evaluator
import maestro.flowexecutor.maestro3.commands.LoadedFlow
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
import maestro.flowexecutor.maestro3.commands.Scripts
import maestro.flowexecutor.maestro3.commands.flowName

/**
 * Executes a loaded flow: the starting scope, `FlowStarted`, the commands, and what is stopped and checked
 * after them. Whoever built the ports ends the execution: it closes the script engine, finishes the artifacts
 * and sends `FlowFinished`.
 *
 * It throws for a throw where no step is open, such as one while the starting scope is built.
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
     * Each of the two is cut off at its cap, which is a failure that comes after those of the steps.
     *
     * A cancel by the caller ends the steps and nothing after them: what was left open is still stopped and the
     * app is still asked about, each inside its cap.
     *
     * @param baseEnv the variables the executor sets.
     * @param executionJob the job of the execution. The caller has cancelled when it is cancelled, and only then.
     * @return the flow's failure, or null when nothing failed. Whether the caller cancelled is not in it: whoever
     * ends the execution asks [executionJob].
     */
    suspend fun execute(loaded: LoadedFlow, options: FlowOptions, baseEnv: Map<String, String>, executionJob: Job): Failure? {
        val flow = loaded.flow
        val scope = scriptCall(scripts) { startingScope(flow, options, baseEnv, evaluator) }
        val steps = StepExecutor(device, evaluator, scripts, artifacts, events, loaded.subflows, executionJob, caps)
        val ofSteps = when (scope) {
            is Evaluated.Bad -> scope.failure
            is Evaluated.Ok -> {
                events.flowStarted(flowName(flow.header), flow.header.tags, scope.value.appId.value)
                val body = steps.executeFlowBody(
                    flow,
                    CommandIds::inFlow,
                    scope.value,
                    parentStepId = null,
                    headerEnvInScope = true,
                    onlyLines = options.lines,
                )
                when (body) {
                    is StepOutcome.Failed -> body.failure
                    is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> null
                }
            }
        }
        val stopCutOff =
            cutOffUnless(capped(caps.stopOpenMs) { device.stopOpen() }, "Stopping what the flow left open", caps.stopOpenMs)
        val check = when (scope) {
            is Evaluated.Bad -> CrashCheck(found = null)
            is Evaluated.Ok -> capped(caps.crashCheckMs) { CrashCheck(device.crash(scope.value.appId)) }
        }
        val checkCutOff = cutOffUnless(check, "The check for a crash of the app", caps.crashCheckMs)
        return check?.found?.copy(stepFailure = ofSteps) ?: steps.crashed ?: ofSteps ?: stopCutOff ?: checkCutOff
    }
}

/** The failure of a step that was open when the caller cancelled, and of an execution the caller cancelled. */
internal fun cancelledByCaller(): Cancelled = Cancelled(FailureCodes.CANCELLED, "The caller cancelled the execution")

/** What the check for a crash came to, when it was not cut off. */
private class CrashCheck(val found: AppCrashed?)

/**
 * What [stage] gives, or null when it was still going after [capMs] and was cut off there. The caller's cancel
 * does not end a stage of teardown, and does not take its cap off: only the cap ends it.
 */
internal suspend fun <T : Any> capped(capMs: Long, stage: suspend () -> T): T? =
    withContext(NonCancellable) { withTimeoutOrNull(capMs) { stage() } }

/** The failure a stage cut off at its cap is, or null when [done] says it ended by itself. */
internal fun cutOffUnless(done: Any?, stage: String, capMs: Long): InternalError? = if (done == null) cutOff(stage, capMs) else null

/** The failure of a stage that was still going at its cap and was cut off there. */
internal fun cutOff(stage: String, capMs: Long): InternalError =
    InternalError(Maestro3FailureCodes.TEARDOWN_TIMED_OUT, "$stage was cut off at its cap of $capMs ms")

/** The verdict [failure] decides, by the contract's table. No failure is a pass. */
internal fun verdictOf(failure: Failure?): Verdict = when (failure) {
    null -> Verdict.Passed
    is ExpectationFailed, is AppCrashed, is FlowInvalid, is ScriptFailed -> Verdict.Failed
    is DeviceUnavailable, is InternalError -> Verdict.Errored
    is Cancelled -> Verdict.Cancelled
}
