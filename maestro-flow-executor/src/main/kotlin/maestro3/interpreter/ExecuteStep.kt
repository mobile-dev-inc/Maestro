@file:Suppress("MatchingDeclarationName") // The file is named for what it does, as the design's file layout names it.

package maestro.flowexecutor.maestro3.interpreter

import dev.mobile.devicecore.prototype.api.AppId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.CommandIds
import maestro.flowexecutor.contract.CommandIds.FlowList
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.commands.DeviceCommand
import maestro.flowexecutor.maestro3.commands.DeviceStep
import maestro.flowexecutor.maestro3.commands.Evaluated
import maestro.flowexecutor.maestro3.commands.EvaluatedCondition
import maestro.flowexecutor.maestro3.commands.Evaluator
import maestro.flowexecutor.maestro3.commands.Flow
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.FlowToRun
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
import maestro.flowexecutor.maestro3.commands.RepeatCommand
import maestro.flowexecutor.maestro3.commands.RetryCommand
import maestro.flowexecutor.maestro3.commands.RunFlowCommand
import maestro.flowexecutor.maestro3.commands.RunScriptCommand
import maestro.flowexecutor.maestro3.commands.Scope
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.Scripts
import maestro.flowexecutor.maestro3.commands.TakeScreenshotStep
import maestro.flowexecutor.maestro3.commands.describeAsWritten
import maestro.flowexecutor.maestro3.commands.startingEnv
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind
import java.nio.file.Path

/** What selects every command of a list. */
private val EVERY_COMMAND: (FlowCommand) -> Boolean = { true }

/** Why a `repeat` was skipped. It is one sentence for a count of zero and for a condition that did not hold, and repeats no value. */
private const val REPEAT_MADE_NO_PASS = "the repeat made no pass"

/**
 * Executes the commands of one execution. [executeStep] is the one function every command goes through, and
 * the only source of step events: it gives the step its id and sends its `StepStarted` and `StepFinished`.
 *
 * @param subflows each flow file a `runFlow` names, by its checked real path.
 * @param executionJob the job of the execution, or null when it has none, and then nobody can cancel it. A
 * cancellation is the caller's only when this job is cancelled.
 * @param caps how long `onFlowComplete` may take.
 * @param externalEnv the variables the caller passed in, which win over the `env` of any flow file's header.
 */
internal class StepExecutor(
    private val device: StepDevice,
    private val evaluator: Evaluator,
    private val scripts: Scripts,
    private val artifacts: ArtifactSink,
    private val events: Events,
    private val subflows: Map<Path, Flow>,
    private val executionJob: Job?,
    private val caps: Caps,
    private val externalEnv: Map<String, String>,
) {
    private var nextStepId = 0

    /** Whether the caller has cancelled the execution. */
    private val cancelled: Boolean get() = executionJob?.isCancelled == true

    /** The first step that ended as a crash of the app, when one did. A crash fails every step around it, so it fails the flow. */
    var crashed: AppCrashed? = null
        private set

    /**
     * A flow file, the top-level one and every one a `runFlow` names: its `onFlowStart`, its commands, which are
     * skipped when `onFlowStart` failed, and then its `onFlowComplete`, whatever came before.
     *
     * `onFlowComplete` is capped: a hook that is still going at its cap is cut off, and the flow fails as an
     * `InternalError`. It does not execute at all once the caller has cancelled, since no step starts after a
     * cancel. A cancel that lands while it executes comes out of the cap as thrown, once the hook's steps have
     * ended, and is a failure here like any other throw: nothing is thrown from a flow's body.
     *
     * A hook gets no step of its own: its commands are steps beside the flow's commands, under [parentStepId].
     *
     * This is the one place a flow's file is put in the scope, so a path a script of [flow] writes is resolved
     * from [flow]'s own file, whichever flow it is.
     *
     * @param idOf the id of the command at a position in one of [flow]'s lists.
     * @param scope what the flow's commands can read, but for its file.
     * @param headerEnvInScope whether [scope] already has the `env` of [flow]'s header, as the starting scope
     * has the top-level flow's. When it has not, as for a `runFlow` file, the header's `env` is evaluated here
     * and wins over a variable of the same name in [scope], and what the caller passed in wins over it, as it
     * does over the top-level flow's. A value that cannot be evaluated is the failure, and nothing of the flow
     * executes.
     * @param onlyLines the lines of [flow]'s file to execute, or null for the whole flow. With a range, [flow]'s
     * hooks are off, and only the commands of [flow] whose first line is in it execute, each of them whole and
     * under the id it has in the whole flow. The range is the caller's, of the top-level file, so a `runFlow`
     * file is given none: it executes whole, its hooks included.
     * @return the first `Failed` of the three lists, in that order, and else `Passed`.
     */
    suspend fun executeFlowBody(
        flow: Flow,
        idOf: (FlowList, Int) -> String,
        scope: Scope,
        parentStepId: Int?,
        headerEnvInScope: Boolean,
        onlyLines: IntRange?,
    ): StepOutcome {
        val inFile = scope.copy(script = scope.script.copy(mentioningFile = flow.mentioningFile))
        val inFlow = if (headerEnvInScope) {
            inFile
        } else {
            when (val env = scriptCall(scripts) { evaluator.variables(flow.header.env, inFile.script, onTop = externalEnv) }) {
                is Evaluated.Ok -> inFile.child(env.value).child(externalEnv)
                is Evaluated.Bad -> return StepOutcome.Failed(env.failure)
            }
        }
        val list: suspend (List<FlowCommand>, FlowList, (FlowCommand) -> Boolean) -> StepOutcome = { commands, which, selected ->
            executeList(commands, { index -> idOf(which, index) }, inFlow, parentStepId, selected)
        }
        val hook: (FlowCommand) -> Boolean = { onlyLines == null }
        val beforeComplete = when (val started = list(flow.header.onFlowStart, FlowList.OnFlowStart, hook)) {
            is StepOutcome.Failed -> started
            is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned ->
                list(flow.commands, FlowList.Commands) { onlyLines == null || it.at.startLine in onlyLines }
        }
        val completed = when {
            cancelled -> StepOutcome.Passed
            else -> unlessItThrows("`onFlowComplete`", { StepOutcome.Failed(it) }) {
                withTimeoutOrNull(caps.onFlowCompleteMs) { list(flow.header.onFlowComplete, FlowList.OnFlowComplete, hook) }
                    ?: StepOutcome.Failed(cutOff("`onFlowComplete`", caps.onFlowCompleteMs))
            }
        }
        return when (beforeComplete) {
            is StepOutcome.Failed -> beforeComplete
            is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> completed
        }
    }

    /**
     * A list of commands, in order. It is `Failed` at its first `Failed` step and stops there, and else `Passed`.
     * Once the caller has cancelled, the next command starts no step and fails the list as cancelled.
     *
     * @param selected which of [commands] execute. One that is left out keeps its place, so the ids of the rest
     * do not change.
     */
    suspend fun executeList(
        commands: List<FlowCommand>,
        idOf: (Int) -> String,
        scope: Scope,
        parentStepId: Int?,
        selected: (FlowCommand) -> Boolean = EVERY_COMMAND,
    ): StepOutcome {
        commands.forEachIndexed { index, command ->
            if (selected(command)) {
                when (val outcome = executeStep(command, idOf(index), scope, parentStepId)) {
                    is StepOutcome.Failed -> return outcome
                    is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> Unit
                }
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
            is RunFlowCommand -> {
                val evaluate = { evaluator.runFlow(command, scope) }
                reported(command, commandId, parentStepId, evaluate, { it.description }, { it.optional }) { stepId, runFlow ->
                    whenItHolds(runFlow.condition) { Ended(runFlow(command, commandId, runFlow.env, scope, stepId)) }
                }
            }
            is RepeatCommand -> {
                val evaluate = { evaluator.repeat(command, scope) }
                reported(command, commandId, parentStepId, evaluate, { it.description }, { it.optional }) { stepId, repeat ->
                    repeat(command, commandId, repeat.times, scope, stepId)
                }
            }
            is RetryCommand -> {
                val evaluate = { evaluator.retry(command, scope) }
                reported(command, commandId, parentStepId, evaluate, { it.description }, { it.optional }) { stepId, retry ->
                    Ended(retry(command, commandId, retry.maxRetries, scope, stepId))
                }
            }
            is RunScriptCommand -> {
                val evaluate = { evaluator.runScript(command, scope) }
                reported(command, commandId, parentStepId, evaluate, { it.description }, { it.optional }) { _, runScript ->
                    whenItHolds(runScript.condition) { runScript(command, runScript.env, scope) }
                }
            }
        }

    /**
     * What [body] gives when [condition] holds, and a command without a condition is not held back. A command
     * whose condition does not hold is skipped, and one whose condition could not be asked fails with why. It
     * is the one function the `when` of a `runFlow` and of a `runScript` goes through.
     */
    private suspend fun whenItHolds(condition: EvaluatedCondition?, body: suspend () -> Ended): Ended = when (val asked = ask(condition)) {
        is Asked.CouldNotTell -> Ended(StepOutcome.Failed(asked.failure))
        is Asked.DoesNotHold -> Ended(StepOutcome.Skipped("the condition did not hold"))
        is Asked.Holds -> body()
    }

    /**
     * What is inside a `runFlow`: the flow file it names, hooks and all, or the commands written under it. They
     * are steps under [stepId].
     *
     * @param env the `runFlow`'s `env`, which what is inside reads beside the variables of [scope].
     */
    private suspend fun runFlow(command: RunFlowCommand, commandId: String, env: Map<String, String>, scope: Scope, stepId: Int): StepOutcome {
        val inside = scope.child(env)
        return when (val flow = command.flow) {
            is FlowToRun.InFile -> {
                val idOf = { list: FlowList, index: Int -> CommandIds.inSubflow(commandId, list, index) }
                executeFlowBody(subflows.getValue(flow.file.path), idOf, inside, stepId, headerEnvInScope = false, onlyLines = null)
            }
            is FlowToRun.Inline -> executeList(flow.commands, { CommandIds.subcommand(commandId, it) }, inside, stepId)
        }
    }

    /**
     * The script file of a `runScript`, executed once. A script that throws is the step's failure. What the
     * script printed is the step's, however the script ended.
     *
     * This is the one place a script file is put in what a script reads, so a path the script writes, for a
     * file to upload, is resolved from the script's own file and not from the flow's.
     *
     * @param env the `runScript`'s `env`, which the script reads beside the variables of [scope], and nothing
     * after it does.
     */
    private suspend fun runScript(command: RunScriptCommand, env: Map<String, String>, scope: Scope): Ended {
        val inScript = scope.child(env).script.copy(mentioningFile = command.script.mentioningFile)
        val script = scriptCall(scripts) { scripts.run(command.script.source, inScript) }
        val outcome = when (script) {
            is ScriptOutcome.Returned -> StepOutcome.Passed
            is ScriptOutcome.Threw -> StepOutcome.Failed(script.failure)
        }
        return Ended(outcome, console = script.console)
    }

    /**
     * The passes of a `repeat`, each a step for every command inside it, under [stepId]. The loop ends when
     * [times] passes are done or when the `while` condition does not hold, whichever comes first, and it ends
     * at a pass that failed, with that failure. A `repeat` that made no pass, for either reason, is skipped: the
     * contract has a command whose condition does not hold finish `Skipped`, which is what Maestro 2 does.
     *
     * @param times how many passes at most, as it was when the loop started, or null for no count.
     */
    private suspend fun repeat(command: RepeatCommand, commandId: String, times: Int?, scope: Scope, stepId: Int): Ended {
        val printed = mutableListOf<String>()
        var passes = 0
        var ended: PassEnded? = null
        while (ended == null && (times == null || passes < times)) {
            ended = pass(command, commandId, scope, stepId, printed)
            if (ended == null) passes++
        }
        val outcome = when (ended) {
            is PassEnded.Failed -> ended.outcome
            is PassEnded.ConditionDidNotHold, null -> if (passes == 0) StepOutcome.Skipped(REPEAT_MADE_NO_PASS) else StepOutcome.Passed
        }
        return Ended(outcome, console = printed)
    }

    /**
     * One pass of a `repeat`: its `while` condition, evaluated and asked now, and then its commands.
     *
     * @param printed what the condition's scripts print is added to it.
     * @return how the loop ended, or null when the pass was made and the loop goes on.
     */
    private suspend fun pass(command: RepeatCommand, commandId: String, scope: Scope, stepId: Int, printed: MutableList<String>): PassEnded? {
        val condition = command.whileCondition?.let { written ->
            val evaluated = scriptCall(scripts) { evaluator.condition(written, scope) }
            printed += evaluated.console
            when (evaluated) {
                is Evaluated.Ok -> evaluated.value
                is Evaluated.Bad -> return PassEnded.Failed(StepOutcome.Failed(evaluated.failure))
            }
        }
        return when (val asked = ask(condition)) {
            is Asked.CouldNotTell -> PassEnded.Failed(StepOutcome.Failed(asked.failure))
            is Asked.DoesNotHold -> PassEnded.ConditionDidNotHold
            is Asked.Holds -> {
                val idOf = { index: Int -> CommandIds.subcommand(commandId, index) }
                when (val outcome = executeList(command.commands, idOf, scope, stepId)) {
                    is StepOutcome.Failed -> PassEnded.Failed(outcome)
                    is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> null
                }
            }
        }
    }

    /**
     * The attempts of a `retry`, each a step for every command inside it, under [stepId]. There is another
     * attempt only after one that failed an expectation, and only while fewer than [maxRetries] have followed
     * the first. A step that failed in an attempt stays failed.
     *
     * @return what the last attempt came to.
     */
    private suspend fun retry(command: RetryCommand, commandId: String, maxRetries: Int, scope: Scope, stepId: Int): StepOutcome {
        var retries = 0
        while (true) {
            val attempt = executeList(command.commands, { CommandIds.subcommand(commandId, it) }, scope, stepId)
            val again = when (attempt) {
                is StepOutcome.Failed -> absorbed(attempt.failure) && retries < maxRetries
                is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> false
            }
            if (!again) return attempt
            retries++
        }
    }

    /**
     * Whether [condition] holds. A command without one is not held back. The device is asked only when nothing
     * known already says no, and is asked no more once a look says no.
     *
     * A look that fails an expectation is the answer no. A look that fails in any other way could not tell,
     * and that failure is the command's: a device that is gone does not mean "not visible".
     */
    private suspend fun ask(condition: EvaluatedCondition?): Asked {
        if (condition == null) return Asked.Holds
        if (!condition.isTrue) return Asked.DoesNotHold
        condition.looks.forEach { look ->
            when (val outcome = device.perform(look).outcome) {
                is StepOutcome.Failed ->
                    return if (absorbed(outcome.failure)) Asked.DoesNotHold else Asked.CouldNotTell(outcome.failure)
                is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> Unit
            }
        }
        return Asked.Holds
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
     * Once the caller has cancelled, no step starts: a command whose values were still being evaluated, or were
     * not yet, fails as cancelled and sends nothing. A step that is open when the cancel lands ends `Failed` with
     * a `Cancelled` failure whatever its body came to, since a call that was interrupted can come back as done or
     * as failed in some other way. A cancel that lands while the listeners hear that the step started ends the
     * step the same way, and [body] is not done: nothing is asked of the device for a step after the cancel.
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
        val evaluated = unlessItThrows("`${command.name}`", { Evaluated.Bad(it) }) { scriptCall(scripts, evaluate) }
        if (cancelled) return StepOutcome.Failed(cancelledByCaller())
        val stepId = nextStepId++
        val ended = when (evaluated) {
            is Evaluated.Bad -> {
                events.stepStarted(stepId, parentStepId, commandId, command, describeAsWritten(command))
                Ended(StepOutcome.Failed(evaluated.failure))
            }
            is Evaluated.Ok -> {
                events.stepStarted(stepId, parentStepId, commandId, command, description(evaluated.value))
                val ended = if (cancelled) {
                    Ended(StepOutcome.Failed(cancelledByCaller()))
                } else {
                    unlessItThrows("`${command.name}`", { Ended(StepOutcome.Failed(it)) }) { body(stepId, evaluated.value) }
                }
                val outcome = if (cancelled) StepOutcome.Failed(cancelledByCaller()) else applyOptional(ended.outcome, optional(evaluated.value))
                Ended(outcome, ended.evidence, ended.console)
            }
        }
        events.stepFinished(stepId, ended.outcome, ended.evidence, evaluated.console + ended.console)
        crashed = crashed ?: ((ended.outcome as? StepOutcome.Failed)?.failure as? AppCrashed)
        return ended.outcome
    }

    /**
     * `optional`: a failure of a step that is [optional] is a warning, which keeps the failure, when it is one
     * the absorb rule takes. No other failure is absorbed, and no other outcome changes.
     */
    private fun applyOptional(outcome: StepOutcome, optional: Boolean): StepOutcome = when (outcome) {
        is StepOutcome.Failed -> if (optional && absorbed(outcome.failure)) StepOutcome.Warned(outcome.failure) else outcome
        is StepOutcome.Passed, is StepOutcome.Skipped, is StepOutcome.Warned -> outcome
    }

    /**
     * The one absorb rule: whether [failure] is an expectation that was not met, which `optional` makes a
     * warning, a `retry` tries again after, and a condition's look takes as the answer no. No other failure is.
     */
    private fun absorbed(failure: Failure): Boolean = when (failure) {
        is ExpectationFailed -> true
        is AppCrashed, is FlowInvalid, is ScriptFailed, is DeviceUnavailable, is Cancelled, is InternalError -> false
    }

    /**
     * What [work] gives, or what [failed] makes of the `InternalError` that anything it throws is. Nothing is
     * thrown on. It is for a step, and for a stage where no step is open.
     *
     * A cancellation is thrown for more than one reason, and is told apart by what was cancelled. When what is
     * executing here has been cancelled, [work] was cut off: by the cap of the `onFlowComplete` it is in, or by
     * the caller, and then whoever asked says so in place of this failure. A cancellation thrown while nothing
     * here was cancelled is [work]'s own, such as a timeout inside a device call, and is an unexpected throw.
     *
     * @param doing what [work] is, for the failure's message.
     */
    suspend fun <T> unlessItThrows(doing: String, failed: (InternalError) -> T, work: suspend () -> T): T =
        @Suppress("TooGenericExceptionCaught") // Anything a step or a stage throws is its failure.
        try {
            work()
        } catch (thrown: Exception) {
            val cutOff = thrown is CancellationException && !currentCoroutineContext().isActive
            failed(
                if (cutOff) {
                    InternalError(Maestro3FailureCodes.TEARDOWN_TIMED_OUT, "$doing was cut off before it ended")
                } else {
                    InternalError(
                        code = FailureCodes.INTERNAL_ERROR,
                        message = "Maestro failed in $doing in a way it did not expect: $thrown",
                        detail = thrown.stackTraceToString(),
                    )
                },
            )
        }

    /** What came of asking whether a condition holds. */
    private sealed interface Asked {
        data object Holds : Asked

        data object DoesNotHold : Asked

        /** A look failed in a way that is not an answer. */
        class CouldNotTell(val failure: Failure) : Asked
    }

    /** How a pass of a `repeat` ended the loop. */
    private sealed interface PassEnded {
        /** The `while` condition did not hold, so the pass was not made. */
        data object ConditionDidNotHold : PassEnded

        /** The condition could not be evaluated or asked, or a step of the pass failed. */
        class Failed(val outcome: StepOutcome.Failed) : PassEnded
    }

    /**
     * How a step's body ended, with what the device found on the way.
     *
     * @property console what the scripts evaluated in the body printed, a line each.
     */
    private class Ended(val outcome: StepOutcome, val evidence: StepEvidence? = null, val console: List<String> = emptyList())
}

/**
 * The one way into the script port while a flow executes: every call that can evaluate a script is made
 * through it.
 *
 * A script blocks the thread it is evaluated on, so [call] is made on a thread that may block. When what waits
 * for it is cancelled, by the caller or by a cap, that thread is interrupted and [scripts] is told to stop: the
 * interrupt ends a script that is executing its own code, a script that never returns included, and the stop
 * ends one that waits for an answer to a request, which an interrupt does not reach. This returns once the
 * script has ended.
 */
internal suspend fun <T> scriptCall(scripts: Scripts, call: () -> T): T = coroutineScope {
    val evaluating = async(Dispatchers.IO) { runInterruptible { call() } }
    try {
        evaluating.await()
    } catch (cutOff: CancellationException) {
        withContext(NonCancellable + Dispatchers.IO) { scripts.stop() }
        throw cutOff
    }
}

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
