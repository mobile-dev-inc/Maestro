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
     * Each of the two is a stage of its own: one that is cut off at its cap, or that throws, is that stage's
     * failure. It replaces no failure from before it and does not keep the stage after it from running. So is
     * building the starting scope, where no step is open either.
     *
     * A cancel by the caller ends the steps and nothing after them: what was left open is still stopped and the
     * app is still asked about, each inside its cap.
     *
     * @param baseEnv the variables the executor sets.
     * @param executionJob the job of the execution, or null when it has none. The caller has cancelled when it
     * is cancelled, and only then.
     * @return what failed, each failure where it happened. Which of them is the flow's is [decidingFailure]'s to
     * say, once the execution has ended.
     */
    suspend fun execute(loaded: LoadedFlow, options: FlowOptions, baseEnv: Map<String, String>, executionJob: Job?): Failures {
        val flow = loaded.flow
        val steps =
            StepExecutor(device, evaluator, scripts, artifacts, events, loaded.subflows, executionJob, caps, options.env)
        val scope = steps.unlessItThrows("building the starting scope", { Evaluated.Bad(it) }) {
            scriptCall(scripts) { startingScope(flow, options, baseEnv, evaluator) }
        }
        val ofFlow = when (scope) {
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
        val stop = stage(steps, "Stopping what the flow left open", caps.stopOpenMs, { it }) {
            device.stopOpen()
            null
        }
        val check = when (scope) {
            is Evaluated.Bad -> CrashCheck()
            is Evaluated.Ok -> stage(steps, "The check for a crash of the app", caps.crashCheckMs, { CrashCheck(failure = it) }) {
                CrashCheck(found = device.crash(scope.value.appId))
            }
        }
        return Failures(check.found, steps.crashed, ofFlow, listOf(stop, check.failure))
    }

    /**
     * What a stage of teardown gives, or what [failed] makes of the failure it is when it was still going at its
     * cap and was cut off there, or threw.
     *
     * @param name what the stage is, for the failure's message.
     */
    private suspend fun <T> stage(steps: StepExecutor, name: String, capMs: Long, failed: (InternalError) -> T, stage: suspend () -> T): T =
        steps.unlessItThrows(name.replaceFirstChar { it.lowercase() }, failed) {
            val done = capped(capMs) { Done(stage()) }
            if (done == null) failed(cutOff(name, capMs)) else done.value
        }
}

/**
 * What failed in one execution, each failure where it happened.
 *
 * @property crashFound the crash the check after the flow found.
 * @property crashedStep the first step that ended as a crash of the app.
 * @property ofFlow the first failure before teardown: a step's, or what kept the flow from starting.
 * @property ofTeardown what each stage after the flow failed with, in the order of the stages. A stage that did
 * not fail is null.
 */
internal class Failures(
    val crashFound: AppCrashed? = null,
    val crashedStep: AppCrashed? = null,
    val ofFlow: Failure? = null,
    val ofTeardown: List<Failure?> = emptyList(),
) {
    /** These failures, and after them what the next stage of teardown failed with, if it did. */
    fun then(ofNextStage: Failure?): Failures = Failures(crashFound, crashedStep, ofFlow, ofTeardown + ofNextStage)
}

/**
 * The failure that decides the verdict of an execution, or null when nothing failed. It is the one place the
 * order is written, and every ending goes through it.
 *
 * A cancel by the caller comes first, whatever else failed. Then a crash: the one the check found, which has
 * the platform's report and carries the flow's first failure as the failure it explains, and else the one a
 * step ran into. With neither it is the first failure in the order things happened: the flow's, and then each
 * stage of teardown's.
 *
 * @param cancelled whether the caller cancelled the execution.
 */
internal fun decidingFailure(cancelled: Boolean, failed: Failures): Failure? = when {
    cancelled -> cancelledByCaller()
    failed.crashFound != null -> failed.crashFound.copy(stepFailure = failed.ofFlow)
    else -> failed.crashedStep ?: failed.ofFlow ?: failed.ofTeardown.firstOrNull { it != null }
}

/** The failure of a step that was open when the caller cancelled, and of an execution the caller cancelled. */
internal fun cancelledByCaller(): Cancelled = Cancelled(FailureCodes.CANCELLED, "The caller cancelled the execution")

/** What the check for a crash came to: the crash it found, or the failure the check itself was. */
private class CrashCheck(val found: AppCrashed? = null, val failure: InternalError? = null)

/** What a stage gave. It tells a stage that gave nothing from one that was cut off. */
private class Done<T>(val value: T)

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
