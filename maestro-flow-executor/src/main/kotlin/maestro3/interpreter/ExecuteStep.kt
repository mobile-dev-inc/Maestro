@file:Suppress("MatchingDeclarationName") // The file is named for what it does, as the design's file layout names it.

package maestro.flowexecutor.maestro3.interpreter

import dev.mobile.devicecore.prototype.api.AppId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import maestro.flowexecutor.contract.CommandIds.FlowList
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.commands.DeviceCommand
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
import maestro.flowexecutor.maestro3.commands.describeAsWritten
import maestro.flowexecutor.maestro3.commands.startingEnv

/**
 * Executes the commands of one execution. [executeStep] is the one function every command goes through, and
 * the only source of step events: it gives the step its id and sends its `StepStarted` and `StepFinished`.
 *
 * Not built yet: `runFlow`, `repeat`, `retry` and `runScript` each fail as "not built", and `optional` and the
 * hooks are not read.
 *
 * @param executionJob the job of the execution. A cancellation is the caller's only when this job is cancelled.
 */
internal class StepExecutor(
    private val device: StepDevice,
    private val evaluator: Evaluator,
    private val events: Events,
    private val executionJob: Job,
) {
    private var nextStepId = 0

    /**
     * The commands of a flow file.
     *
     * @param idOf the id of the command at a position in one of [flow]'s lists.
     */
    suspend fun executeFlowBody(flow: Flow, idOf: (FlowList, Int) -> String, scope: Scope, parentStepId: Int?): StepOutcome =
        executeList(flow.commands, { index -> idOf(FlowList.Commands, index) }, scope, parentStepId)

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
            is DeviceCommand ->
                reported(command, commandId, parentStepId, evaluator.step(command, scope), { it.description }) { evaluated ->
                    val performed = device.perform(evaluated.step)
                    Ended(performed.outcome, performed.evidence)
                }
            is RunFlowCommand, is RepeatCommand, is RetryCommand, is RunScriptCommand ->
                reported(command, commandId, parentStepId, Evaluated.Ok(describeAsWritten(command)), { it }) {
                    Ended(StepOutcome.Failed(InternalError(FailureCodes.INTERNAL_ERROR, "`${command.name}` is not built")))
                }
        }

    /**
     * Takes the next step id, sends `StepStarted`, does [body] and sends `StepFinished`. When the command could
     * not be evaluated, the step starts with its description as written and fails at once.
     *
     * This is where a throw nobody expected becomes the step's `InternalError`.
     *
     * @param description what to call the step, from what was evaluated.
     */
    private suspend fun <T> reported(
        command: FlowCommand,
        commandId: String,
        parentStepId: Int?,
        evaluated: Evaluated<T>,
        description: (T) -> String,
        body: suspend (T) -> Ended,
    ): StepOutcome {
        val stepId = nextStepId++
        val ended = when (evaluated) {
            is Evaluated.Bad -> {
                events.stepStarted(stepId, parentStepId, commandId, command, describeAsWritten(command))
                Ended(StepOutcome.Failed(evaluated.failure))
            }
            is Evaluated.Ok -> {
                events.stepStarted(stepId, parentStepId, commandId, command, description(evaluated.value))
                @Suppress("TooGenericExceptionCaught") // Anything a step throws is the step's failure.
                try {
                    body(evaluated.value)
                } catch (thrown: Exception) {
                    if (thrown is CancellationException && executionJob.isCancelled) throw thrown
                    Ended(StepOutcome.Failed(unexpected(command, thrown)))
                }
            }
        }
        events.stepFinished(stepId, ended.outcome, ended.evidence, evaluated.console)
        return ended.outcome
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
 * The one function that builds the starting scope: the variables the flow starts with, and the app it tests.
 * The header is evaluated against a [ScriptScope], since there is no [Scope] before there is an app.
 *
 * The app is the one the flow's header names, and else the one in [options]. A flow with neither has no scope.
 *
 * @param baseEnv the variables the executor sets.
 */
internal fun startingScope(flow: Flow, options: FlowOptions, baseEnv: Map<String, String>, evaluator: Evaluator): Evaluated<Scope> {
    val outside = ScriptScope(baseEnv + options.env, flow.mentioningFile)
    val flowEnv = flow.header.env.mapValues { (name, written) ->
        when (val value = evaluator.headerValue(written, name, outside)) {
            is Evaluated.Ok -> value.value
            is Evaluated.Bad -> return value
        }
    }
    val script = ScriptScope(startingEnv(baseEnv, flowEnv, options.env), flow.mentioningFile)
    val written = flow.header.appId
    val appId = if (written == null) {
        options.appId ?: return Evaluated.Bad(
            FlowInvalid(Maestro3FailureCodes.APP_ID_MISSING, "The flow names no app: give it an `appId`, or pass one with the execution's options"),
        )
    } else {
        when (val value = evaluator.headerValue(written, "appId", script)) {
            is Evaluated.Ok -> value.value
            is Evaluated.Bad -> return value
        }
    }
    return Evaluated.Ok(Scope(script, AppId(appId)))
}
