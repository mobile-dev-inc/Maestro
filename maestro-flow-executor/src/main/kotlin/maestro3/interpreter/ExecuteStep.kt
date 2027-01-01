@file:Suppress("MatchingDeclarationName") // The file is named for what it does, as the design's file layout names it.

package maestro.flowexecutor.maestro3.interpreter

import dev.mobile.devicecore.prototype.api.AppId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.CommandIds.FlowList
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.commands.DeviceCommand
import maestro.flowexecutor.maestro3.commands.DeviceStep
import maestro.flowexecutor.maestro3.commands.Evaluated
import maestro.flowexecutor.maestro3.commands.Evaluator
import maestro.flowexecutor.maestro3.commands.Flow
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
import maestro.flowexecutor.maestro3.commands.RepeatCommand
import maestro.flowexecutor.maestro3.commands.RetryCommand
import maestro.flowexecutor.maestro3.commands.RunFlowCommand
import maestro.flowexecutor.maestro3.commands.RunScriptCommand
import maestro.flowexecutor.maestro3.commands.Scope
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.TakeScreenshotStep
import maestro.flowexecutor.maestro3.commands.describeAsWritten
import maestro.flowexecutor.maestro3.commands.startingEnv
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind

/**
 * Executes the commands of one execution. [executeStep] is the one function every command goes through, and
 * the only source of step events: it gives the step its id and sends its `StepStarted` and `StepFinished`.
 *
 * Not built yet: `runFlow`, `repeat`, `retry` and `runScript` each fail as "not built".
 *
 * @param executionJob the job of the execution. A cancellation is the caller's only when this job is cancelled.
 * @param caps how long `onFlowComplete` may take.
 */
internal class StepExecutor(
    private val device: StepDevice,
    private val evaluator: Evaluator,
    private val artifacts: ArtifactSink,
    private val events: Events,
    private val executionJob: Job,
    private val caps: Caps,
) {
    private var nextStepId = 0

    /** Whether the caller has cancelled the execution. */
    private val cancelled: Boolean get() = executionJob.isCancelled

    /**
     * A flow file, the top-level one and every one a `runFlow` names: its `onFlowStart`, its commands, which are
     * skipped when `onFlowStart` failed, and then its `onFlowComplete`, whatever came before.
     *
     * `onFlowComplete` is capped: a hook that is still going at its cap is cut off, and the flow fails as an
     * `InternalError`. It does not execute at all once the caller has cancelled, since no step starts after a
     * cancel.
     *
     * A hook gets no step of its own: its commands are steps beside the flow's commands, under [parentStepId].
     *
     * @param idOf the id of the command at a position in one of [flow]'s lists.
     * @return the first `Failed` of the three lists, in that order, and else `Passed`.
     */
    suspend fun executeFlowBody(flow: Flow, idOf: (FlowList, Int) -> String, scope: Scope, parentStepId: Int?): StepOutcome {
        val list: suspend (List<FlowCommand>, FlowList) -> StepOutcome = { commands, which ->
            executeList(commands, { index -> idOf(which, index) }, scope, parentStepId)
        }
        val beforeComplete = when (val started = list(flow.header.onFlowStart, FlowList.OnFlowStart)) {
            is StepOutcome.Failed -> started
            is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> list(flow.commands, FlowList.Commands)
        }
        val completed = when {
            cancelled -> StepOutcome.Passed
            else -> withTimeoutOrNull(caps.onFlowCompleteMs) { list(flow.header.onFlowComplete, FlowList.OnFlowComplete) }
                ?: StepOutcome.Failed(
                    InternalError(Maestro3FailureCodes.TEARDOWN_TIMED_OUT, "`onFlowComplete` was cut off at its cap of ${caps.onFlowCompleteMs} ms"),
                )
        }
        return when (beforeComplete) {
            is StepOutcome.Failed -> beforeComplete
            is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> completed
        }
    }

    /** A list of commands, in order. It is `Failed` at its first `Failed` step and stops there, and else `Passed`. */
    suspend fun executeList(commands: List<FlowCommand>, idOf: (Int) -> String, scope: Scope, parentStepId: Int?): StepOutcome {
        commands.forEachIndexed { index, command ->
            when (val outcome = executeStep(command, idOf(index), scope, parentStepId)) {
                is StepOutcome.Failed -> return outcome
                is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> Unit
            }
        }
        return StepOutcome.Passed
    }

    /** One occurrence of [command]: one step, whatever comes of it. */
    suspend fun executeStep(command: FlowCommand, commandId: String, scope: Scope, parentStepId: Int?): StepOutcome =
        when (command) {
            is DeviceCommand -> {
                val evaluate = { evaluator.step(command, scope) }
                reported(command, commandId, parentStepId, evaluate, { it.description }, { it.optional }) { stepId, step ->
                    val performed = device.perform(step.step)
                    Ended(withItsScreenshotKept(stepId, step.step, performed), performed.evidence)
                }
            }
            is RunFlowCommand, is RepeatCommand, is RetryCommand, is RunScriptCommand ->
                reported(command, commandId, parentStepId, { Evaluated.Ok(describeAsWritten(command)) }, { it }, { false }) { _, _ ->
                    Ended(StepOutcome.Failed(InternalError(FailureCodes.INTERNAL_ERROR, "`${command.name}` is not built")))
                }
        }

    /**
     * The step's outcome, once the screenshot a `takeScreenshot` took is in the bundle under the name the flow
     * gave it. A name the artifact writer refuses is the flow's mistake, and fails the step.
     */
    private suspend fun withItsScreenshotKept(stepId: Int, step: DeviceStep, performed: Performed): StepOutcome {
        val screenshot = performed.screenshot
        if (step !is TakeScreenshotStep || screenshot == null) return performed.outcome
        return when (val write = artifacts.write(stepId, ArtifactKind.TAKE_SCREENSHOT, ArtifactFormat.PNG, step.fileName, screenshot)) {
            is ArtifactWrite.Written -> performed.outcome
            is ArtifactWrite.NameRejected -> StepOutcome.Failed(FlowInvalid(Maestro3FailureCodes.ARTIFACT_NAME_INVALID, write.reason))
        }
    }

    /**
     * Evaluates the command, takes the next step id, sends `StepStarted`, does [body] and sends `StepFinished`.
     * So a step starts after its values are known, with them in its description. When the command could not be
     * evaluated, the step starts with its description as written and fails at once.
     *
     * This is where a throw nobody expected becomes the step's `InternalError`, from evaluating as from [body].
     *
     * @param evaluate the command's values. It is where the step's scripts are evaluated, so it is called
     * through [scriptCall].
     * @param description what to call the step, from what was evaluated.
     * @param optional whether the command's `optional` key, as evaluated, is true.
     */
    private suspend fun <T> reported(
        command: FlowCommand,
        commandId: String,
        parentStepId: Int?,
        evaluate: () -> Evaluated<T>,
        description: (T) -> String,
        optional: (T) -> Boolean,
        body: suspend (stepId: Int, T) -> Ended,
    ): StepOutcome {
        val evaluated = unlessItThrows(command, { Evaluated.Bad(it) }) { scriptCall(evaluate) }
        val stepId = nextStepId++
        val ended = when (evaluated) {
            is Evaluated.Bad -> {
                events.stepStarted(stepId, parentStepId, commandId, command, describeAsWritten(command))
                Ended(StepOutcome.Failed(evaluated.failure))
            }
            is Evaluated.Ok -> {
                events.stepStarted(stepId, parentStepId, commandId, command, description(evaluated.value))
                val ended = unlessItThrows(command, { Ended(StepOutcome.Failed(it)) }) { body(stepId, evaluated.value) }
                Ended(applyOptional(ended.outcome, optional(evaluated.value)), ended.evidence)
            }
        }
        events.stepFinished(stepId, ended.outcome, ended.evidence, evaluated.console)
        return ended.outcome
    }

    /**
     * The one absorb rule of `optional`: a failed expectation of a step that is [optional] is a warning, which
     * keeps the failure. No other failure is absorbed, and no other outcome changes.
     */
    private fun applyOptional(outcome: StepOutcome, optional: Boolean): StepOutcome = when (outcome) {
        is StepOutcome.Failed -> when (val failure = outcome.failure) {
            is ExpectationFailed -> if (optional) StepOutcome.Warned(failure) else outcome
            is AppCrashed, is FlowInvalid, is ScriptFailed, is DeviceUnavailable, is Cancelled, is InternalError -> outcome
        }
        is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> outcome
    }

    /**
     * What [work] gives, or what [failed] makes of the `InternalError` that anything it throws is. The caller's
     * cancel is not a failure of the step and is thrown on.
     */
    private suspend fun <T> unlessItThrows(command: FlowCommand, failed: (InternalError) -> T, work: suspend () -> T): T =
        @Suppress("TooGenericExceptionCaught") // Anything a step throws is the step's failure.
        try {
            work()
        } catch (thrown: Exception) {
            if (thrown is CancellationException && cancelled) throw thrown
            failed(unexpected(command, thrown))
        }

    private fun unexpected(command: FlowCommand, thrown: Exception): InternalError =
        InternalError(
            code = FailureCodes.INTERNAL_ERROR,
            message = "Maestro failed in `${command.name}` in a way it did not expect: $thrown",
            detail = thrown.stackTraceToString(),
        )

    /** How a step's body ended, with what the device found on the way. */
    private class Ended(val outcome: StepOutcome, val evidence: StepEvidence? = null)
}

/**
 * The one way into the script port while a flow executes: every call that can evaluate a script is made
 * through it.
 *
 * A script blocks the thread it is evaluated on, so [call] is made on a thread that may block. A cancel
 * interrupts that thread, which ends the script that is executing on it, a script that never returns included.
 */
internal suspend fun <T> scriptCall(call: () -> T): T = runInterruptible(Dispatchers.IO) { call() }

/**
 * The one function that builds the starting scope: the variables the flow starts with, and the app it tests.
 * The header is evaluated against a [ScriptScope], since there is no [Scope] before there is an app.
 *
 * The header's `env` is evaluated in the order written. Each value reads the variables the flow would start with
 * if the header ended just before it: what the executor sets, the header's values before it, and what the caller
 * passes in, which wins there as it does for the flow's scripts. The `appId` is evaluated last, once.
 *
 * The app is the one the flow's header names, and else the one in [options]. A flow with neither has no scope.
 *
 * @param baseEnv the variables the executor sets.
 */
internal fun startingScope(flow: Flow, options: FlowOptions, baseEnv: Map<String, String>, evaluator: Evaluator): Evaluated<Scope> {
    val flowEnv = LinkedHashMap<String, String>()
    val soFar = { ScriptScope(startingEnv(baseEnv, flowEnv, options.env), flow.mentioningFile) }
    flow.header.env.forEach { (name, written) ->
        when (val value = evaluator.headerValue(written, name, soFar())) {
            is Evaluated.Ok -> flowEnv[name] = value.value
            is Evaluated.Bad -> return value
        }
    }
    val script = soFar()
    val written = flow.header.appId
    val appId = if (written == null) {
        options.appId?.let(::AppId) ?: return Evaluated.Bad(
            FlowInvalid(Maestro3FailureCodes.APP_ID_MISSING, "The flow names no app: give it an `appId`, or pass one with the execution's options"),
        )
    } else {
        when (val app = evaluator.appId(written, script)) {
            is Evaluated.Ok -> app.value
            is Evaluated.Bad -> return app
        }
    }
    return Evaluated.Ok(Scope(script, appId))
}
