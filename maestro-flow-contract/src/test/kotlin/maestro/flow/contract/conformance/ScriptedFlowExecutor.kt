package maestro.flow.contract.conformance

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import maestro.flow.contract.Cancelled
import maestro.flow.contract.CommandIds
import maestro.flow.contract.CommandInfo
import maestro.flow.contract.Diagnostic
import maestro.flow.contract.ExpectationFailed
import maestro.flow.contract.Failure
import maestro.flow.contract.FailureCodes
import maestro.flow.contract.FlowEvent
import maestro.flow.contract.FlowExecutionResult
import maestro.flow.contract.FlowExecutor
import maestro.flow.contract.FlowFile
import maestro.flow.contract.FlowFinished
import maestro.flow.contract.FlowInfo
import maestro.flow.contract.FlowInvalid
import maestro.flow.contract.FlowListener
import maestro.flow.contract.FlowOptions
import maestro.flow.contract.FlowStarted
import maestro.flow.contract.InternalError
import maestro.flow.contract.InvalidFlowException
import maestro.flow.contract.OutputWritten
import maestro.flow.contract.StepFinished
import maestro.flow.contract.StepIds
import maestro.flow.contract.StepOutcome
import maestro.flow.contract.StepStarted
import maestro.flow.contract.Verdict
import maestro.flow.contract.id
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.coroutines.coroutineContext

/** The device [ScriptedFlowExecutor] executes on. All it can do is wait. */
class FakeDevice {
    private val never = CompletableDeferred<Unit>()

    /** Suspends until the caller is cancelled. */
    suspend fun waitUntilCancelled() = never.await()
}

/** One way [ScriptedFlowExecutor] can break the contract. Each fault breaks one rule and leaves the others alone. */
enum class Fault {
    /** Follows the contract. */
    None,

    /** Sends no `StepFinished` for the step that fails, nor for a step that is cancelled. */
    DropsStepFinished,

    /** Gives every step the id of the first one. */
    RepeatsStepIds,

    /** Sends no `FlowFinished` for a flow that does not load. */
    SkipsFlowFinishedWhenInvalid,

    /** Sends no `FlowFinished` after a cancel. */
    SkipsFlowFinishedOnCancel,

    /** Turns the verdict into `Errored` when a listener throws. */
    ListenerThrowDecidesVerdict,

    /** Throws from `execute`, after `FlowFinished`, when a step fails. */
    ThrowsOnFailure,

    /** Returns the `Cancelled` result after a cancel instead of rethrowing the cancellation. */
    SwallowsCancellation,

    /** Reports command ids from a counter in `execute`, so they are not the ids `readFlow` gives. */
    CountsCommandIds,

    /** Makes a subflow's command ids from its file and index only, so two uses of one subflow share ids. */
    SharesSubflowIds,
}

/**
 * A flow executor for a line-based script, which exists to prove the conformance suite: with [Fault.None]
 * it follows the contract, and with any other fault it breaks one rule.
 *
 * A script has one command per line. Blank lines are ignored.
 *
 * - `pass`: a step that passes.
 * - `fail`: a step that fails.
 * - `wait`: a step that waits on the device until the execution is cancelled.
 * - `loop <n> <command>`: executes the command n times, one step per pass.
 * - `run <file>`: runs another script as a subflow. The file is relative to the script's own directory.
 *
 * Anything else is a problem at that line, and the flow does not load.
 */
class ScriptedFlowExecutor(private val fault: Fault = Fault.None) : FlowExecutor<FakeDevice> {

    /** What listeners threw during the last execution. This is the executor's log of them. */
    val listenerErrors = mutableListOf<Exception>()

    override fun readFlow(flowFile: FlowFile): FlowInfo = ScriptLoader(flowFile, fault).load().toFlowInfo()

    override suspend fun execute(
        flowFile: FlowFile,
        device: FakeDevice,
        options: FlowOptions,
        listeners: List<FlowListener>,
    ): FlowExecutionResult {
        listenerErrors.clear()
        val run = ScriptRun(flowFile.id, device, listeners, fault, listenerErrors)
        val script = try {
            ScriptLoader(flowFile, fault).load()
        } catch (invalid: InvalidFlowException) {
            val failure = FlowInvalid(
                code = FailureCodes.FLOW_INVALID,
                message = "The flow does not load: ${invalid.diagnostics.first().message}",
                diagnostics = invalid.diagnostics,
            )
            return run.finish(failure, sendFlowFinished = fault != Fault.SkipsFlowFinishedWhenInvalid)
        }

        run.emit(FlowStarted(run.flowId, script.name, tags = emptyList(), appId = options.appId, startedAt = Instant.now()))
        val commands = script.commands.filter { options.lines == null || it.line in options.lines!! }
        val failure = try {
            run.runAll(commands, parentStepId = null)
        } catch (cancellation: CancellationException) {
            val cancelled = Cancelled(code = FailureCodes.CANCELLED, message = "The caller cancelled the execution")
            val result = run.finish(cancelled, sendFlowFinished = fault != Fault.SkipsFlowFinishedOnCancel)
            if (fault == Fault.SwallowsCancellation) return result
            throw cancellation
        }

        val result = run.finish(failure, sendFlowFinished = true)
        if (fault == Fault.ThrowsOnFailure && failure != null) error("The flow failed: ${failure.message}")
        return result
    }
}

private enum class Action { Pass, Fail, Wait, Loop, Run }

private class Script(val file: Path, val commands: List<ScriptCommand>, val files: List<Path>) {
    val name: String get() = file.fileName.toString().substringBeforeLast('.')

    fun toFlowInfo(): FlowInfo = FlowInfo(
        name = name,
        tags = emptyList(),
        appId = null,
        properties = emptyMap(),
        files = files,
        warnings = emptyList(),
        onFlowStart = emptyList(),
        commands = commands.map { it.toCommandInfo() },
        onFlowComplete = emptyList(),
    )
}

private class ScriptCommand(
    val id: String,
    val action: Action,
    val text: String,
    val file: Path,
    val line: Int,
    val passes: Int = 1,
    val children: List<ScriptCommand> = emptyList(),
    val subflow: Script? = null,
) {
    val name: String get() = action.name.lowercase()

    fun toCommandInfo(): CommandInfo = CommandInfo(
        id = id,
        name = name,
        description = text,
        file = file,
        startLine = line,
        endLine = line,
        children = children.map { it.toCommandInfo() },
        subflow = subflow?.toFlowInfo(),
    )
}

/** Loads a script and its subflows. It collects every problem it finds, then throws them together. */
private class ScriptLoader(private val flowFile: FlowFile, private val fault: Fault) {

    private val root = flowFile.workspaceRoot.normalize()
    private val diagnostics = mutableListOf<Diagnostic>()

    fun load(): Script {
        val top = flowFile.path.normalize()
        val script = loadFile(top, flowFile.text, parentId = null, referencedAt = top to 1, open = emptyList())
        if (script == null || diagnostics.isNotEmpty()) throw InvalidFlowException(diagnostics.toList())
        return script
    }

    private fun loadFile(file: Path, givenText: String?, parentId: String?, referencedAt: Pair<Path, Int>, open: List<Path>): Script? {
        val text = givenText ?: read(file, referencedAt, open) ?: return null
        val lines = text.lines().mapIndexed { index, line -> index + 1 to line.trim() }.filter { it.second.isNotEmpty() }
        val commands = lines.mapIndexedNotNull { index, (line, commandText) ->
            parse(commandText, CommandIds.of(CommandIds.Section.Commands, index, parentId), file, line, open + file)
        }
        val subflowFiles = commands.flatMap { it.subflowFiles() }.distinct()
        return Script(file, commands, files = subflowFiles)
    }

    private fun ScriptCommand.subflowFiles(): List<Path> =
        children.flatMap { it.subflowFiles() } + (subflow?.let { listOf(it.file) + it.files } ?: emptyList())

    private fun read(file: Path, referencedAt: Pair<Path, Int>, open: List<Path>): String? {
        val problem = when {
            !file.startsWith(root) -> "outside_workspace" to "$file is outside the workspace root $root"
            file in open -> "subflow_cycle" to "$file runs itself"
            !Files.isRegularFile(file) -> "file_not_found" to "$file does not exist"
            else -> return Files.readString(file)
        }
        diagnostics += Diagnostic(problem.first, problem.second, referencedAt.first, referencedAt.second, column = null)
        return null
    }

    private fun parse(text: String, id: String, file: Path, line: Int, open: List<Path>): ScriptCommand? {
        val words = text.split(Regex("\\s+"), limit = 3)
        return when {
            text == "pass" -> ScriptCommand(id, Action.Pass, text, file, line)
            text == "fail" -> ScriptCommand(id, Action.Fail, text, file, line)
            text == "wait" -> ScriptCommand(id, Action.Wait, text, file, line)
            words[0] == "loop" && words.size == 3 && words[1].toIntOrNull() != null -> {
                val child = parse(words[2], CommandIds.of(CommandIds.Section.Children, 0, id), file, line, open)
                child?.let { ScriptCommand(id, Action.Loop, text, file, line, passes = words[1].toInt(), children = listOf(it)) }
            }
            words[0] == "run" && words.size == 2 -> {
                val subflowFile = file.resolveSibling(words[1]).normalize()
                // A subflow's commands are placed under the command that runs it. The fault places them under
                // the subflow's file, which is the same for every command that runs it.
                val parentId = if (fault == Fault.SharesSubflowIds) root.relativize(subflowFile).joinToString("/") else id
                val subflow = loadFile(subflowFile, givenText = null, parentId, referencedAt = file to line, open)
                subflow?.let { ScriptCommand(id, Action.Run, text, file, line, subflow = it) }
            }
            else -> {
                diagnostics += Diagnostic("unknown_command", "\"$text\" is not a command", file, line, column = 1)
                null
            }
        }
    }
}

/** One execution of a script: the step counter, the listeners and the steps themselves. */
private class ScriptRun(
    val flowId: String,
    private val device: FakeDevice,
    private val listeners: List<FlowListener>,
    private val fault: Fault,
    private val listenerErrors: MutableList<Exception>,
) {
    private var stepCount = 0
    private var commandCount = 0

    /**
     * Sends an event to each listener in turn and waits for each. A listener that throws is noted and
     * otherwise ignored. An event that has begun reaches every listener, even when the execution is being
     * cancelled.
     */
    suspend fun emit(event: FlowEvent) = withContext(NonCancellable) {
        for (listener in listeners) {
            try {
                when (event) {
                    is FlowStarted -> listener.onFlowStarted(event)
                    is StepStarted -> listener.onStepStarted(event)
                    is StepFinished -> listener.onStepFinished(event)
                    is OutputWritten -> listener.onOutputWritten(event)
                    is FlowFinished -> listener.onFlowFinished(event)
                }
            } catch (thrown: Exception) {
                listenerErrors += thrown
            }
        }
    }

    /** Builds the result from the failure that ended the flow, if any, and sends `FlowFinished` with it. */
    suspend fun finish(failure: Failure?, sendFlowFinished: Boolean): FlowExecutionResult {
        val result = when {
            fault == Fault.ListenerThrowDecidesVerdict && listenerErrors.isNotEmpty() -> FlowExecutionResult(
                verdict = Verdict.Errored,
                failure = InternalError(code = FailureCodes.INTERNAL_ERROR, message = "A listener threw"),
                outputs = emptyList(),
            )
            else -> FlowExecutionResult(verdict = verdictOf(failure), failure = failure, outputs = emptyList())
        }
        if (sendFlowFinished) emit(FlowFinished(flowId, result, finishedAt = Instant.now()))
        return result
    }

    private fun verdictOf(failure: Failure?): Verdict = when (failure) {
        null -> Verdict.Passed
        is Cancelled -> Verdict.Cancelled
        is InternalError -> Verdict.Errored
        else -> Verdict.Failed
    }

    /** Executes commands in order and stops at the first failure, which it returns. */
    suspend fun runAll(commands: List<ScriptCommand>, parentStepId: String?): Failure? {
        for (command in commands) {
            coroutineContext.ensureActive()
            runStep(command, parentStepId)?.let { return it }
        }
        return null
    }

    private suspend fun runStep(command: ScriptCommand, parentStepId: String?): Failure? {
        stepCount += 1
        commandCount += 1
        val stepId = if (fault == Fault.RepeatsStepIds) StepIds.of(1) else StepIds.of(stepCount)
        val commandId = if (fault == Fault.CountsCommandIds) commandCount.toString() else command.id
        emit(
            StepStarted(flowId, stepId, parentStepId, commandId, command.name, command.text, command.file, command.line, Instant.now()),
        )
        val failure = try {
            perform(command, stepId)
        } catch (cancellation: CancellationException) {
            val cancelled = Cancelled(code = FailureCodes.CANCELLED, message = "The caller cancelled the execution")
            if (fault != Fault.DropsStepFinished) emit(stepFinished(stepId, cancelled))
            throw cancellation
        }
        val dropped = fault == Fault.DropsStepFinished && command.action == Action.Fail
        if (!dropped) emit(stepFinished(stepId, failure))
        return failure
    }

    private suspend fun perform(command: ScriptCommand, stepId: String): Failure? = when (command.action) {
        Action.Pass -> null
        Action.Fail -> ExpectationFailed(code = FailureCodes.EXPECTATION_FAILED, message = "Line ${command.line} fails")
        Action.Wait -> {
            device.waitUntilCancelled()
            null
        }
        Action.Loop -> (1..command.passes).firstNotNullOfOrNull { runAll(command.children, parentStepId = stepId) }
        Action.Run -> runAll(command.subflow?.commands.orEmpty(), parentStepId = stepId)
    }

    private fun stepFinished(stepId: String, failure: Failure?) = StepFinished(
        flowId = flowId,
        stepId = stepId,
        outcome = if (failure == null) StepOutcome.Passed else StepOutcome.Failed(failure),
        failure = failure,
        consoleOutput = emptyList(),
        finishedAt = Instant.now(),
    )
}
