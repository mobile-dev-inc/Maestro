package maestro.flowexecutor.conformance

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.CommandIds
import maestro.flowexecutor.contract.CommandIds.FlowList
import maestro.flowexecutor.contract.CommandInfo
import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowEvent
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowExecutor
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import maestro.utils.artifacts.ArtifactCollector
import maestro.utils.artifacts.ArtifactEntry
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind
import maestro.utils.artifacts.ArtifactManifest
import maestro.utils.artifacts.ArtifactManifestWriter
import maestro.utils.artifacts.BundleLayout
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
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

    /** Reports command ids from a counter in `execute`, so they point at no command `readFlow` gives. */
    CountsCommandIds,

    /** Makes a subflow's command ids from its file and index only, so two uses of one subflow share ids that point nowhere. */
    SharesSubflowIds,

    /**
     * Sends the `StepFinished` and `FlowFinished` that follow a cancel from the cancelled coroutine as it is,
     * so a listener that suspends never receives them.
     */
    DropsEventsWhenCancelled,

    /** Throws from `execute`, after `FlowFinished`, when the flow passes. */
    ThrowsAfterPassing,

    /** Reports, for each step, the id of the command next to its own, with its own file and line. */
    PermutesCommandIds,

    /** Reports every step as written in the top-level flow's file, also a step of a subflow. */
    ReportsTopLevelFile,

    /** Sends `FlowFinished` twice. */
    SendsFlowFinishedTwice,

    /** Returns a result that is not the one `FlowFinished` carried. */
    ReturnsDifferentResult,

    /** Reports a cancelled execution as `Failed`, with an `ExpectationFailed`. */
    CancelReportsFailed,

    /** Sends `FlowStarted` for a flow that does not load. */
    StartsInvalidFlow,

    /** Throws `InvalidFlowException` from `execute`, after `FlowFinished`, for a flow that does not load. */
    ThrowsWhenInvalid,

    /** Lets what a listener throws leave `execute`. */
    ListenerThrowEscapes,

    /** Gives different command ids on every second call of `readFlow`. */
    UnstableReadFlowIds,

    /** Gives step ids that go down. */
    DecreasingStepIds,

    /** Gives the first step the id 1. */
    StepIdsStartAtOne,

    /** Leaves out the step id 1, so the ids are 0, 2, 3 and so on. */
    SkipsAStepId,

    /**
     * Gives each top-level command the id of the command after it, in `readFlow` and in `execute` alike, so
     * each id points at a different command.
     */
    SwapsCommandInfoIds,

    /** Gives the steps inside a loop or a subflow a null parent. */
    NestedStepsHaveNoParent,

    /** Gives a loop, and a command that runs a subflow, no step of its own. */
    ContainersHaveNoStep,

    /** Gives each step inside a loop or a subflow its own id as its parent. */
    ParentNotYetStarted,

    /** Gives each top-level step after the first the step before it as its parent, which has finished by then. */
    ParentAlreadyFinished,

    /** Gives each step inside a loop or a subflow the outermost open step as its parent, however deep it is. */
    ParentIsOutermostOpenStep,

    /**
     * Gives a loop one more step per pass, under the loop's own step and with the loop's command id, and makes
     * it the parent of that pass's steps. A command has one step each time it executes, and a pass is not a
     * command.
     */
    LoopHasAStepPerPass,

    /** Sends the `StepFinished` of the last step inside a loop or a subflow after its parent's. */
    ParentFinishesBeforeChild,

    /** Sends the log's one `ArtifactWritten` after `FlowFinished` instead of before it. */
    SendsEventAfterFlowFinished,

    /** Gives the `FlowInvalid` of a flow that does not load no diagnostics. */
    InvalidFlowHasNoDiagnostics,

    /** Reports a flow that does not load with an `ExpectationFailed`. */
    InvalidFlowHasWrongFailure,

    /** Never writes `manifest.json`. */
    WritesNoManifest,

    /** Writes no `manifest.json` after a cancel. */
    SkipsManifestOnCancel,

    /** Writes no `manifest.json` for a flow that does not load. */
    SkipsManifestWhenInvalid,

    /** Writes a `manifest.json` without the last entry of the manifest the result carries. */
    ManifestFileDiffersFromResult,

    /** Writes `stray.txt` into the output directory without recording or announcing it. */
    WritesAnUnlistedFile,

    /** Adds an entry for `logs/crash.txt` to the manifest, in the result and in the file, and announces it, but writes no such file. */
    ListsAFileThatDoesNotExist,

    /**
     * When it takes a failure screenshot, also writes and announces `screenshots/extra.png` without recording
     * it, so the folder holds one more file than its entry's count.
     */
    WritesAnUncountedFile,

    /** Writes `execution.log` into the workspace root. */
    WritesIntoTheWorkspace,

    /** Appends a line break to the flow's own file. */
    ChangesAWorkspaceFile,

    /** Sends no `ArtifactWritten` for `logs/maestro.log`. */
    DoesNotAnnounceTheLog,

    /** Sends the log's `ArtifactWritten` twice. */
    AnnouncesTheLogTwice,

    /** Besides the log's `ArtifactWritten`, sends one more whose `relativePath` is the log's absolute path. */
    AlsoAnnouncesAnAbsolutePath,

    /** Writes and records a failed step's screenshot, so its folder entry counts it, but sends no `ArtifactWritten` for it. */
    DoesNotAnnounceTheScreenshot,

    /** Writes and announces no screenshot for a failed step. */
    TakesNoFailureScreenshot,

    /** Announces the failed step's screenshot with a null step id. */
    FailureScreenshotHasNoStep,

    /**
     * Gives a command that fails two steps, both `Failed` and both with the command's id: a step of its own, and
     * inside it a step for the attempt, which has the screenshot. A command has one step each time it executes,
     * and an attempt is not a command. Only a top-level `fail` gets the second step.
     */
    FailingCommandHasTwoSteps,

    /** Lists and announces a file by a path that starts with `../`, which is a file beside the output directory. */
    ListsAPathAboveTheOutputDirectory,

    /** Lists and announces a file beside the output directory by its absolute path. */
    ListsAnAbsolutePath,

    /** Lists and announces `linked.txt`, a symbolic link in the output directory to a file beside it. */
    ListsALinkToOutside,

    /** Writes `manifest.json` beside the output directory and leaves a symbolic link to it in its place. */
    ManifestIsALinkToOutside,

    /** Lists `device-logs`, a symbolic link in the output directory to a folder beside it, as a folder of no files. */
    FolderEntryIsALinkToOutside,

    /** Leaves `linked-folder`, a symbolic link to a folder beside the output directory, in it and lists nothing for it. */
    LinksAnUnlistedFolder,

    /** Announces the log with the step id 999, which no step has. */
    AnnouncesAStepThatNeverStarted,

    /** Announces the log with the kind `SCREEN_RECORDING`, while its entry says `MAESTRO_LOG`. */
    AnnouncesTheLogAsARecording,

    /** Takes no screenshot for a failed step, and announces the log as that step's `SCREENSHOT` instead. */
    AnnouncesTheLogAsTheScreenshot,

    /** Goes on to execute the commands after the one that failed, and still reports the flow as failed. */
    ContinuesAfterFailure,

    /** Gives the result of a flow that failed at a step the verdict `Failed` and no failure. */
    FailedResultHasNoFailure,

    /** Reports the step that was running when the flow was cancelled as `Passed`. */
    CancelledStepReportsPassed,

    /** Goes on to execute the commands after the cancelled one, then reports the flow as cancelled. */
    StartsStepsAfterCancel,

    /** Writes `manifest.json` after it has sent `FlowFinished`. */
    WritesManifestAfterFlowFinished,

    /** Throws `InvalidFlowException` from `readFlow` for every flow, also one that `execute` runs. */
    ReadFlowRejectsEveryFlow,

    /** Reports the step of a top-level `fail` as `Passed`, and takes no screenshot for it. The flow still fails. */
    ReportsFailedStepAsPassed,

    /** Reports the step of a top-level `fail` as `Warned`, and takes no screenshot for it. The flow still fails. */
    ReportsFailedStepAsWarned,

    /** Reports the step of a top-level `fail` as `Failed` with a `Cancelled` failure, and takes no screenshot for it. The flow still fails. */
    ReportsFailedStepAsCancelled,

    /**
     * Leaves the executor as it is. The harness's `SecondStepFails` flow starts with a retry whose command
     * fails in the first attempt and passes in the second, so the retry passes. This is not a fault: a step
     * may finish `Failed` inside a command that passes, and that does not end the flow.
     */
    FirstCommandRetries,

    /** Gives each top-level `pass` command two steps, one after the other, with the command's id and no parent. */
    TopLevelPassHasTwoSteps,

    /** Reports the step of a `warn` command as `Failed`. The flow still carries on and passes. */
    WarnedStepReportsFailed,

    /** Reports the step of a `warn` command as `Passed`. It still takes the screenshot. */
    WarnedStepReportsPassed,

    /** Ends the flow after a `warn` step, with the verdict `Passed`, so the commands after it do not execute. */
    StopsAfterAWarnedStep,

    /** Carries on after a `warn` step, then reports the flow as `Failed` with that step's failure. */
    WarnedStepFailsTheFlow,

    /** Takes no screenshot for a `warn` step. */
    TakesNoScreenshotForAWarnedStep,

    /** Reports the step of a `flaky` command that failed as `Warned`. */
    FailedAttemptReportsWarned,

    /** Reports the step of a `flaky` command that failed as `Passed`. It still takes the screenshot. */
    FailedAttemptReportsPassed,

    /** Gives a `flaky` command no step for the attempt in which it fails. */
    SkipsTheFailedAttemptsStep,

    /** Reports the step of a retry that passed at its second attempt as `Failed`, with the first attempt's failure. The flow still passes. */
    RetryStepReportsFailed,

    /**
     * Gives a retry one more step per attempt, under the retry's own step and with the retry's command id, and
     * makes it the parent of that attempt's steps.
     */
    RetryHasAStepPerAttempt,

    /** Reports the step of a loop or a subflow command as `Passed` when a step inside it failed. The flow still fails. */
    ContainerReportsPassed,

    /** Reports the step of a loop or a subflow command as `Warned` when a step inside it failed. The flow still fails. */
    ContainerReportsWarned,

    /**
     * Gives the step of a loop or a subflow command a failure of its own when a step inside it failed, with
     * another message than the inner step's.
     */
    ContainerCarriesAnotherFailure,

    /** Sends the `StepFinished` of a `Warned` step with a null `failure` field. */
    WarnedStepHasNoFailureField,

    /** Sends the `StepFinished` of a `Failed` step with a null `failure` field, also that of a cancelled step. */
    FailedStepHasNoFailureField,

    /** Sends the `StepFinished` of a `Passed` step with a failure in its `failure` field. */
    PassedStepCarriesAFailure,

    /**
     * Leaves the executor as it is. The harness's `Passes` flow has a command that is skipped. This is not a
     * fault: a skipped command has one step, which finishes `Skipped`.
     */
    ACommandIsSkipped,
}

/**
 * A flow executor for a line-based script, which exists to prove the conformance suite: with [Fault.None]
 * it follows the contract, and with any other fault it breaks one rule.
 *
 * A script has one command per line. Blank lines are ignored.
 *
 * - `pass`: a step that passes.
 * - `fail`: a step that fails.
 * - `warn`: a step that fails in a command told to carry on. The step finishes `Warned`, with a screenshot,
 *   and the flow goes on.
 * - `skip`: a step that is skipped, as a command whose condition does not hold is.
 * - `wait`: a step that waits on the device until the execution is cancelled.
 * - `flaky`: a step that fails the first time the command executes, with a screenshot, and passes after that.
 * - `retry <command>`: executes the command, and once more if it failed. The retry has one step, and the
 *   command inside has one step per attempt, under it.
 * - `loop <n> <command>`: executes the command n times, one step per pass.
 * - `run <file>`: runs another script as a subflow. The file is relative to the script's own directory.
 *
 * Anything else is a problem at that line, and the flow does not load.
 *
 * Every execution writes a real artifact bundle into the output directory, through the collector and the
 * manifest writer that every executor shares: a log, a screenshot for each `fail` step, and
 * `manifest.json`. The screenshot is a text file with a picture's name, since the device has no screen. The
 * output directory must exist.
 */
class ScriptedFlowExecutor(private val fault: Fault = Fault.None) : FlowExecutor<FakeDevice> {

    /** What listeners threw during the last execution. This is the executor's log of them. */
    val listenerErrors = mutableListOf<Exception>()

    private var readCount = 0

    companion object {
        /** What the diagnostic of [Fault.ReadFlowRejectsEveryFlow] says. */
        const val REFUSAL = "The scripted executor refuses to read this flow"
    }

    override fun readFlow(flowFile: FlowFile): FlowInfo {
        readCount += 1
        if (fault == Fault.ReadFlowRejectsEveryFlow) {
            throw InvalidFlowException(listOf(Diagnostic("refused", REFUSAL, flowFile.path, line = 1, column = null)))
        }
        val differs = fault == Fault.UnstableReadFlowIds && readCount % 2 == 0
        return ScriptLoader(flowFile, fault, swapsIds = differs || fault == Fault.SwapsCommandInfoIds).load().toFlowInfo()
    }

    override suspend fun execute(
        flowFile: FlowFile,
        device: FakeDevice,
        options: FlowOptions,
        listeners: List<FlowListener>,
    ): FlowExecutionResult {
        listenerErrors.clear()
        val run = ScriptRun(flowFile, device, listeners, fault, listenerErrors, options.outputDir)
        val script = try {
            ScriptLoader(flowFile, fault, swapsIds = fault == Fault.SwapsCommandInfoIds).load()
        } catch (invalid: InvalidFlowException) {
            return finishInvalid(run, invalid, options)
        }

        run.emit(FlowStarted(run.flowId, script.name, tags = emptyList(), appId = options.appId, startedAt = Instant.now()))
        val commands = script.commands.filter { options.lines == null || it.line in options.lines!! }
        val failure = try {
            run.runAll(commands, parentStepId = null)
        } catch (cancellation: CancellationException) {
            val cancelled = if (fault == Fault.CancelReportsFailed) {
                ExpectationFailed(code = FailureCodes.EXPECTATION_FAILED, message = "The caller cancelled the execution")
            } else {
                Cancelled(code = FailureCodes.CANCELLED, message = "The caller cancelled the execution")
            }
            if (fault == Fault.StartsStepsAfterCancel) withContext(NonCancellable) {
                run.runAll(commands.drop(1), parentStepId = null)
            }
            val result = run.finish(cancelled, sendFlowFinished = fault != Fault.SkipsFlowFinishedOnCancel, afterCancel = true)
            if (fault == Fault.SwallowsCancellation) return result
            throw cancellation
        }

        val result = run.finish(failure ?: run.failureOfAWarnedStep, sendFlowFinished = true)
        if (fault == Fault.ThrowsOnFailure && failure != null) error("The flow failed: ${failure.message}")
        if (fault == Fault.ThrowsAfterPassing && failure == null) error("The flow passed")
        return result
    }

    /** Reports a flow that does not load: a `Failed` result with the diagnostics, and no `FlowStarted`. */
    private suspend fun finishInvalid(run: ScriptRun, invalid: InvalidFlowException, options: FlowOptions): FlowExecutionResult {
        val message = "The flow does not load: ${invalid.diagnostics.first().message}"
        val failure = when (fault) {
            Fault.InvalidFlowHasWrongFailure -> ExpectationFailed(code = FailureCodes.EXPECTATION_FAILED, message = message)
            Fault.InvalidFlowHasNoDiagnostics -> FlowInvalid(code = FailureCodes.FLOW_INVALID, message = message)
            else -> FlowInvalid(code = FailureCodes.FLOW_INVALID, message = message, diagnostics = invalid.diagnostics)
        }
        if (fault == Fault.StartsInvalidFlow) {
            run.emit(FlowStarted(run.flowId, name = "", tags = emptyList(), appId = options.appId, startedAt = Instant.now()))
        }
        val result = run.finish(failure, sendFlowFinished = fault != Fault.SkipsFlowFinishedWhenInvalid)
        if (fault == Fault.ThrowsWhenInvalid) throw invalid
        return result
    }
}

private enum class Action { Pass, Fail, Warn, Skip, Wait, Flaky, Retry, Loop, Run }

/** The commands that are one word and hold nothing. */
private val ONE_WORD_ACTIONS =
    mapOf("pass" to Action.Pass, "fail" to Action.Fail, "warn" to Action.Warn, "skip" to Action.Skip, "wait" to Action.Wait, "flaky" to Action.Flaky)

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

private data class ScriptCommand(
    val id: String,
    val action: Action,
    val text: String,
    val file: Path,
    val line: Int,
    val passes: Int = 1,
    val subcommands: List<ScriptCommand> = emptyList(),
    val subflow: Script? = null,
) {
    val name: String get() = action.name.lowercase()
    val holdsSteps: Boolean get() = action in setOf(Action.Loop, Action.Retry, Action.Run)

    fun toCommandInfo(): CommandInfo = CommandInfo(
        id = id,
        name = name,
        description = text,
        file = file,
        startLine = line,
        endLine = line,
        subcommands = subcommands.map { it.toCommandInfo() },
        subflow = subflow?.toFlowInfo(),
    )
}

/** Loads a script and its subflows. It collects every problem it finds, then throws them together. */
private class ScriptLoader(private val flowFile: FlowFile, private val fault: Fault, private val swapsIds: Boolean) {

    private val root = flowFile.workspaceRoot.normalize()
    private val diagnostics = mutableListOf<Diagnostic>()

    fun load(): Script {
        val top = flowFile.path.normalize()
        val script = loadFile(top, flowFile.text, runFlowId = null, referencedAt = top to 1, open = emptyList())
        if (script == null || diagnostics.isNotEmpty()) throw InvalidFlowException(diagnostics.toList())
        if (!swapsIds) return script
        val commands = script.commands
        return Script(script.file, commands.mapIndexed { index, command -> command.copy(id = commands[(index + 1) % commands.size].id) }, script.files)
    }

    /** The id of a command of a flow, or of the subflow that the command with the id [runFlowId] runs. */
    private fun idOf(index: Int, file: Path, runFlowId: String?): String = when {
        runFlowId == null -> CommandIds.inFlow(FlowList.Commands, index)
        // The fault places a subflow's commands under the subflow's file, which is the same for every command
        // that runs it.
        fault == Fault.SharesSubflowIds -> "/${root.relativize(file).joinToString("/")}/${FlowList.Commands.field}/$index"
        else -> CommandIds.inSubflow(runFlowId, FlowList.Commands, index)
    }

    private fun loadFile(file: Path, givenText: String?, runFlowId: String?, referencedAt: Pair<Path, Int>, open: List<Path>): Script? {
        val text = givenText ?: read(file, referencedAt, open) ?: return null
        val lines = text.lines().mapIndexed { index, line -> index + 1 to line.trim() }.filter { it.second.isNotEmpty() }
        val commands = lines.mapIndexedNotNull { index, (line, commandText) ->
            parse(commandText, idOf(index, file, runFlowId), file, line, open + file)
        }
        val subflowFiles = commands.flatMap { it.subflowFiles() }.distinct()
        return Script(file, commands, files = subflowFiles)
    }

    private fun ScriptCommand.subflowFiles(): List<Path> =
        subcommands.flatMap { it.subflowFiles() } + (subflow?.let { listOf(it.file) + it.files } ?: emptyList())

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
        val oneWord = ONE_WORD_ACTIONS[text]
        return when {
            oneWord != null -> ScriptCommand(id, oneWord, text, file, line)
            words[0] == "retry" && words.size > 1 -> {
                val inside = parse(text.substringAfter(words[0]).trim(), CommandIds.subcommand(id, 0), file, line, open)
                inside?.let { ScriptCommand(id, Action.Retry, text, file, line, subcommands = listOf(it)) }
            }
            words[0] == "loop" && words.size == 3 && words[1].toIntOrNull() != null -> {
                val inside = parse(words[2], CommandIds.subcommand(id, 0), file, line, open)
                inside?.let { ScriptCommand(id, Action.Loop, text, file, line, passes = words[1].toInt(), subcommands = listOf(it)) }
            }
            words[0] == "run" && words.size == 2 -> {
                val subflowFile = file.resolveSibling(words[1]).normalize()
                val subflow = loadFile(subflowFile, givenText = null, runFlowId = id, referencedAt = file to line, open)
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
    private val flowFile: FlowFile,
    private val device: FakeDevice,
    private val listeners: List<FlowListener>,
    private val fault: Fault,
    private val listenerErrors: MutableList<Exception>,
    private val outputDir: Path,
) {
    val flowId = flowFile.id
    private val collector = ArtifactCollector(outputDir)
    private var stepCount = 0
    private var commandCount = 0
    private var lastTopLevelStepId: Int? = null
    private val openSteps = ArrayDeque<Int>()
    private var heldBack: StepFinished? = null
    private var screenshotCount = 0
    private var announcedLate: ArtifactWritten? = null
    private var stepWithoutScreenshot: Int? = null
    private val flakyCommandsThatFailed = mutableSetOf<String>()
    private var failedAttempt: Failure? = null
    private var stopped = false

    /** Set only by the fault that fails a flow for a step it carried on after. */
    var failureOfAWarnedStep: Failure? = null
        private set

    /** A folder beside the output directory, where the faults that leave it put their files. */
    private val outsideDir: Path = outputDir.toAbsolutePath().let { it.resolveSibling("${it.fileName}-outside") }

    /**
     * Sends an event to each listener in turn and waits for each. A listener that throws is noted and
     * otherwise ignored. An event that has begun reaches every listener, even when the execution is being
     * cancelled, which is why the listeners are called where a cancel cannot interrupt them.
     */
    suspend fun emit(event: FlowEvent, afterCancel: Boolean = false) {
        if (afterCancel && fault == Fault.DropsEventsWhenCancelled) {
            deliver(event)
        } else {
            withContext(NonCancellable) { deliver(event) }
        }
    }

    private suspend fun deliver(event: FlowEvent) {
        for (listener in listeners) {
            try {
                when (event) {
                    is FlowStarted -> listener.onFlowStarted(event)
                    is StepStarted -> listener.onStepStarted(event)
                    is StepFinished -> listener.onStepFinished(event)
                    is ArtifactWritten -> listener.onArtifactWritten(event)
                    is FlowFinished -> listener.onFlowFinished(event)
                }
            } catch (thrown: Exception) {
                if (fault == Fault.ListenerThrowEscapes) throw thrown
                listenerErrors += thrown
            }
        }
    }

    /**
     * Writes a file of the bundle, then announces it. The file goes through the collector, so the manifest
     * lists it.
     *
     * @param relativePath where the file goes, relative to the output directory.
     * @param stepId the step the file belongs to, or null for a file of the whole execution.
     */
    private suspend fun write(kind: ArtifactKind, format: ArtifactFormat, relativePath: String, stepId: Int?, afterCancel: Boolean = false) {
        collector.allocate(kind, format, relativePath).writeText("$kind of $flowId\n")
        announce(ArtifactWritten(flowId, stepId, kind, relativePath), afterCancel)
    }

    /** Sends a file's `ArtifactWritten`. The faults change whether, when and how often the log's one goes out. */
    private suspend fun announce(event: ArtifactWritten, afterCancel: Boolean) {
        if (event.kind != ArtifactKind.MAESTRO_LOG) return emit(event, afterCancel)
        val failedStep = stepWithoutScreenshot
        when (fault) {
            Fault.DoesNotAnnounceTheLog -> Unit
            Fault.SendsEventAfterFlowFinished -> announcedLate = event
            Fault.AnnouncesAStepThatNeverStarted -> emit(event.copy(stepId = NO_SUCH_STEP), afterCancel)
            Fault.AnnouncesTheLogAsARecording -> emit(event.copy(kind = ArtifactKind.SCREEN_RECORDING), afterCancel)
            Fault.AnnouncesTheLogAsTheScreenshot ->
                emit(if (failedStep == null) event else event.copy(kind = ArtifactKind.SCREENSHOT, stepId = failedStep), afterCancel)
            Fault.AnnouncesTheLogTwice -> repeat(2) { emit(event, afterCancel) }
            Fault.AlsoAnnouncesAnAbsolutePath -> {
                emit(event, afterCancel)
                emit(event.copy(relativePath = outputDir.resolve(event.relativePath).toAbsolutePath().toString()), afterCancel)
            }
            else -> emit(event, afterCancel)
        }
    }

    /**
     * Ends the execution: writes the log and `manifest.json`, builds the result from the failure that ended the
     * flow, if any, and sends `FlowFinished` with it. The bundle is complete before `FlowFinished` goes out.
     */
    suspend fun finish(failure: Failure?, sendFlowFinished: Boolean, afterCancel: Boolean = false): FlowExecutionResult {
        write(ArtifactKind.MAESTRO_LOG, ArtifactFormat.TXT, BundleLayout.MAESTRO_LOG, stepId = null, afterCancel)
        breakTheBundle()
        val manifest = ArtifactManifest(collector.manifest().entries + entriesTheCollectorDoesNotHave(afterCancel))
        if (fault != Fault.WritesManifestAfterFlowFinished) writeManifest(manifest, failure, afterCancel)
        val result = when {
            fault == Fault.ListenerThrowDecidesVerdict && listenerErrors.isNotEmpty() -> FlowExecutionResult(
                verdict = Verdict.Errored,
                failure = InternalError(code = FailureCodes.INTERNAL_ERROR, message = "A listener threw"),
                artifacts = manifest,
            )
            fault == Fault.FailedResultHasNoFailure && failure is ExpectationFailed ->
                FlowExecutionResult(verdict = Verdict.Failed, failure = null, artifacts = manifest)
            else -> FlowExecutionResult(verdict = verdictOf(failure), failure = failure, artifacts = manifest)
        }
        if (sendFlowFinished) {
            val flowFinished = FlowFinished(flowId, result, finishedAt = Instant.now())
            emit(flowFinished, afterCancel)
            if (fault == Fault.SendsFlowFinishedTwice) emit(flowFinished, afterCancel)
            announcedLate?.let { emit(it, afterCancel) }
        }
        if (fault == Fault.WritesManifestAfterFlowFinished) writeManifest(manifest, failure, afterCancel)
        if (fault == Fault.ReturnsDifferentResult) {
            val extra = ArtifactEntry(ArtifactKind.CRASH_REPORT, ArtifactFormat.TXT, "logs/crash.txt")
            return result.copy(artifacts = ArtifactManifest(result.artifacts.entries + extra))
        }
        return result
    }

    /** Writes a file beside the output directory, and returns where it is. */
    private fun writeOutside(relativePath: String): Path {
        val file = outsideDir.resolve(relativePath)
        Files.createDirectories(file.parent)
        return Files.writeString(file, "This file is not in the output directory\n")
    }

    /**
     * The entries a fault adds to the manifest by hand, in the result and in the file alike. Each entry that is
     * a single file is announced too, so that only what the entry says is wrong.
     */
    private suspend fun entriesTheCollectorDoesNotHave(afterCancel: Boolean): List<ArtifactEntry> {
        val entry = when (fault) {
            Fault.ListsAFileThatDoesNotExist -> ArtifactEntry(ArtifactKind.CRASH_REPORT, ArtifactFormat.TXT, MISSING_FILE)
            Fault.ListsAPathAboveTheOutputDirectory -> {
                writeOutside("above.txt")
                ArtifactEntry(ArtifactKind.DEVICE_LOG, ArtifactFormat.TXT, "../${outsideDir.fileName}/above.txt")
            }
            Fault.ListsAnAbsolutePath -> ArtifactEntry(ArtifactKind.DEVICE_LOG, ArtifactFormat.TXT, writeOutside("absolute.txt").toString())
            Fault.ListsALinkToOutside -> {
                Files.createSymbolicLink(outputDir.resolve("linked.txt"), writeOutside("target.txt"))
                ArtifactEntry(ArtifactKind.DEVICE_LOG, ArtifactFormat.TXT, "linked.txt")
            }
            Fault.FolderEntryIsALinkToOutside -> {
                Files.createSymbolicLink(outputDir.resolve("device-logs"), writeOutside("device-logs/a.txt").parent)
                ArtifactEntry(ArtifactKind.DEVICE_LOG, ArtifactFormat.TXT, "device-logs", count = 0)
            }
            else -> return emptyList()
        }
        if (entry.count == null) emit(ArtifactWritten(flowId, stepId = null, entry.kind, entry.relativePath), afterCancel)
        return listOf(entry)
    }

    /** What the faults that write where they should not do, at the end of every execution. */
    private fun breakTheBundle() {
        when (fault) {
            Fault.WritesAnUnlistedFile -> Files.writeString(outputDir.resolve("stray.txt"), "Nothing lists this file\n")
            Fault.LinksAnUnlistedFolder ->
                Files.createSymbolicLink(outputDir.resolve("linked-folder"), writeOutside("unlisted/a.txt").parent)
            Fault.WritesIntoTheWorkspace -> Files.writeString(flowFile.workspaceRoot.resolve("execution.log"), "This is not an input\n")
            Fault.ChangesAWorkspaceFile -> Files.writeString(flowFile.path, "\n", StandardOpenOption.APPEND)
            else -> Unit
        }
    }

    /**
     * Captures the screen for a `fail` step, before the step's `StepFinished`. `fail` stands for a command that
     * looks at the screen, and the capture always works here.
     */
    private suspend fun takeFailureScreenshot(stepId: Int) {
        if (fault == Fault.TakesNoFailureScreenshot) return
        if (fault == Fault.AnnouncesTheLogAsTheScreenshot) {
            stepWithoutScreenshot = stepId
            return
        }
        screenshotCount += 1
        val name = "step-${screenshotCount.toString().padStart(SCREENSHOT_DIGITS, '0')}${BundleLayout.SCREENSHOT_EXTENSION}"
        val path = "${BundleLayout.STEP_SCREENSHOTS_DIR}/$name"
        if (fault == Fault.DoesNotAnnounceTheScreenshot) {
            collector.allocate(ArtifactKind.SCREENSHOT, ArtifactFormat.PNG, path).writeText("Nobody hears of this file\n")
            return
        }
        write(ArtifactKind.SCREENSHOT, ArtifactFormat.PNG, path, if (fault == Fault.FailureScreenshotHasNoStep) null else stepId)
        if (fault == Fault.WritesAnUncountedFile) {
            val extra = "${BundleLayout.STEP_SCREENSHOTS_DIR}/extra${BundleLayout.SCREENSHOT_EXTENSION}"
            Files.writeString(outputDir.resolve(extra), "The collector does not know this file\n")
            emit(ArtifactWritten(flowId, stepId, ArtifactKind.SCREENSHOT, extra))
        }
    }

    /** Writes `manifest.json`. The faults only change whether it is written and what it is given. */
    private fun writeManifest(manifest: ArtifactManifest, failure: Failure?, afterCancel: Boolean) {
        val skipped = when (fault) {
            Fault.WritesNoManifest -> true
            Fault.SkipsManifestOnCancel -> afterCancel
            Fault.SkipsManifestWhenInvalid -> failure is FlowInvalid
            else -> false
        }
        if (skipped) return
        val written = if (fault == Fault.ManifestFileDiffersFromResult) ArtifactManifest(manifest.entries.dropLast(1)) else manifest
        if (fault == Fault.ManifestIsALinkToOutside) {
            Files.createDirectories(outsideDir)
            ArtifactManifestWriter.write(outsideDir, written)
            Files.createSymbolicLink(outputDir.resolve(BundleLayout.MANIFEST_JSON), outsideDir.resolve(BundleLayout.MANIFEST_JSON))
            return
        }
        ArtifactManifestWriter.write(outputDir, written)
    }

    private fun verdictOf(failure: Failure?): Verdict = when (failure) {
        null -> Verdict.Passed
        is Cancelled -> Verdict.Cancelled
        is InternalError -> Verdict.Errored
        else -> Verdict.Failed
    }

    /** Executes commands in order and stops at the first failure, which it returns. */
    suspend fun runAll(commands: List<ScriptCommand>, parentStepId: Int?): Failure? {
        var first: Failure? = null
        for ((index, command) in commands.withIndex()) {
            coroutineContext.ensureActive()
            val reportedId = when (fault) {
                Fault.CountsCommandIds -> (++commandCount).toString()
                Fault.PermutesCommandIds -> commands[(index + 1) % commands.size].id
                else -> command.id
            }
            val failure = runStep(command, reportedId, parentStepId)
            if (fault == Fault.TopLevelPassHasTwoSteps && parentStepId == null && command.action == Action.Pass) {
                runStep(command, reportedId, parentStepId)
            }
            if (failure != null && fault != Fault.ContinuesAfterFailure) return failure
            first = first ?: failure
            if (stopped) return first
        }
        return first
    }

    private suspend fun runStep(command: ScriptCommand, commandId: String, parentStepId: Int?): Failure? {
        if (hasNoStep(command)) return perform(command, commandId, parentStepId)
        val stepId = nextStepId()
        val file = if (fault == Fault.ReportsTopLevelFile) flowFile.path else command.file
        val parent = reportedParent(stepId, parentStepId)
        heldBack?.let { emit(it) }
        heldBack = null
        emit(StepStarted(flowId, stepId, parent, commandId, command.name, command.text, file, command.line, Instant.now()))
        openSteps.addLast(stepId)
        val failure = try {
            perform(command, commandId, if (fault == Fault.NestedStepsHaveNoParent) null else stepId)
        } catch (cancellation: CancellationException) {
            val cancelled = Cancelled(code = FailureCodes.CANCELLED, message = "The caller cancelled the execution")
            val reported = if (fault == Fault.CancelledStepReportsPassed) null else cancelled
            if (fault != Fault.DropsStepFinished) emit(stepFinished(stepId, reported), afterCancel = true)
            throw cancellation
        } finally {
            openSteps.removeLast()
        }
        return finishStep(command, commandId, stepId, parentStepId, failure)
    }

    /** The faults that give a command no step: one that holds steps, or a `flaky` one in the attempt in which it fails. */
    private fun hasNoStep(command: ScriptCommand): Boolean {
        val failsThisTime = command.action == Action.Flaky && command.id !in flakyCommandsThatFailed
        return (fault == Fault.ContainersHaveNoStep && command.holdsSteps) || (fault == Fault.SkipsTheFailedAttemptsStep && failsThisTime)
    }

    /** Ends a step that was not cancelled: the screenshot if it failed by itself, then its `StepFinished`. Returns what the flow is given. */
    private suspend fun finishStep(command: ScriptCommand, commandId: String, stepId: Int, parentStepId: Int?, failure: Failure?): Failure? {
        val topLevelFail = command.action == Action.Fail && parentStepId == null
        if (failure != null && !command.holdsSteps) captureFailure(command, commandId, stepId, failure, topLevelFail)
        val dropped = fault == Fault.DropsStepFinished && command.action == Action.Fail
        if (!dropped) emitStepFinished(stepFinished(stepId, outcomeOf(command, failure, topLevelFail)), nested = parentStepId != null)
        return if (command.action == Action.Warn) carryOnAfter(failure) else failure
    }

    /** What the flow is given for a `warn` step: nothing, so it goes on. The faults end it there, or fail it at the end. */
    private fun carryOnAfter(failure: Failure?): Failure? {
        if (fault == Fault.StopsAfterAWarnedStep) stopped = true
        if (fault == Fault.WarnedStepFailsTheFlow) failureOfAWarnedStep = failure
        return null
    }

    /** What a step that failed by itself does before its `StepFinished`: it takes the screenshot, unless a fault says otherwise. */
    private suspend fun captureFailure(command: ScriptCommand, commandId: String, stepId: Int, failure: Failure?, topLevelFail: Boolean) {
        val misreported = fault in setOf(Fault.ReportsFailedStepAsPassed, Fault.ReportsFailedStepAsWarned, Fault.ReportsFailedStepAsCancelled)
        when {
            topLevelFail && misreported -> Unit
            topLevelFail && fault == Fault.FailingCommandHasTwoSteps -> attempt(command, commandId, stepId, failure)
            command.action == Action.Warn && fault == Fault.TakesNoScreenshotForAWarnedStep -> Unit
            else -> takeFailureScreenshot(stepId)
        }
    }

    /** The fault's step for one attempt of a retry, inside the retry's own step and with the retry's command id. */
    private suspend fun attemptStep(command: ScriptCommand, commandId: String, parentStepId: Int?): Failure? {
        val attempt = nextStepId()
        emit(StepStarted(flowId, attempt, parentStepId, commandId, command.name, command.text, command.file, command.line, Instant.now()))
        val failure = runAll(command.subcommands, parentStepId = attempt)
        emit(stepFinished(attempt, failure))
        return failure
    }

    /** One attempt of a retry: the commands inside it, once. */
    private suspend fun attemptOf(command: ScriptCommand, commandId: String, stepId: Int?): Failure? =
        if (fault == Fault.RetryHasAStepPerAttempt) attemptStep(command, commandId, stepId) else runAll(command.subcommands, parentStepId = stepId)

    /** The fault's second step of a command that failed, inside the command's own step. It has the screenshot. */
    private suspend fun attempt(command: ScriptCommand, commandId: String, parentStepId: Int, failure: Failure?) {
        val attempt = nextStepId()
        emit(StepStarted(flowId, attempt, parentStepId, commandId, command.name, command.text, command.file, command.line, Instant.now()))
        takeFailureScreenshot(attempt)
        emit(stepFinished(attempt, failure))
    }

    /** Sends a `StepFinished`. The fault holds a nested step's back until the next one has been sent. */
    private suspend fun emitStepFinished(event: StepFinished, nested: Boolean) {
        val held = heldBack
        when {
            fault != Fault.ParentFinishesBeforeChild -> emit(event)
            held != null -> {
                heldBack = null
                emit(event)
                emit(held)
            }
            nested -> heldBack = event
            else -> emit(event)
        }
    }

    private fun nextStepId(): Int {
        val number = stepCount++
        return when (fault) {
            Fault.RepeatsStepIds -> 0
            Fault.DecreasingStepIds -> DESCENDING_FROM - number
            Fault.StepIdsStartAtOne -> number + 1
            Fault.SkipsAStepId -> if (number == 0) 0 else number + 1
            else -> number
        }
    }

    private fun reportedParent(stepId: Int, parentStepId: Int?): Int? = when {
        fault == Fault.ParentIsOutermostOpenStep && parentStepId != null -> openSteps.first()
        fault == Fault.ParentNotYetStarted && parentStepId != null -> stepId
        fault == Fault.ParentAlreadyFinished && parentStepId == null -> lastTopLevelStepId.also { lastTopLevelStepId = stepId }
        else -> parentStepId
    }

    /** Does what the command says. [stepId] is the parent of the steps the command holds, if it holds any. */
    private suspend fun perform(command: ScriptCommand, commandId: String, stepId: Int?): Failure? = when (command.action) {
        Action.Pass, Action.Skip -> null
        Action.Fail -> ExpectationFailed(code = FailureCodes.EXPECTATION_FAILED, message = "Line ${command.line} fails")
        Action.Warn -> ExpectationFailed(code = FailureCodes.EXPECTATION_FAILED, message = "Line ${command.line} fails, and the flow goes on")
        Action.Wait -> {
            device.waitUntilCancelled()
            null
        }
        Action.Flaky ->
            if (flakyCommandsThatFailed.add(command.id)) {
                ExpectationFailed(code = FailureCodes.EXPECTATION_FAILED, message = "Line ${command.line} fails the first time")
            } else {
                null
            }
        // A second attempt if the first failed. What the second attempt gives is what the retry gives.
        Action.Retry -> attemptOf(command, commandId, stepId)?.let { first ->
            failedAttempt = first
            attemptOf(command, commandId, stepId)
        }
        Action.Loop -> (1..command.passes).firstNotNullOfOrNull {
            if (fault == Fault.LoopHasAStepPerPass && command.passes > 1) {
                // One more step of the loop command for this pass, which runs the commands inside once.
                runStep(command.copy(passes = 1), commandId, parentStepId = stepId)
            } else {
                runAll(command.subcommands, parentStepId = stepId)
            }
        }
        Action.Run -> runAll(command.subflow?.commands.orEmpty(), parentStepId = stepId)
    }

    private companion object {
        const val DESCENDING_FROM = 1000
        const val SCREENSHOT_DIGITS = 3
        const val NO_SUCH_STEP = 999
        const val MISSING_FILE = "${BundleLayout.LOGS_DIR}/crash.txt"
        val PASSED_ANYWAY = ExpectationFailed(code = FailureCodes.EXPECTATION_FAILED, message = "This step passed")
    }

    private fun stepFinished(stepId: Int, failure: Failure?): StepFinished =
        stepFinished(stepId, if (failure == null) StepOutcome.Passed else StepOutcome.Failed(failure))

    private fun stepFinished(stepId: Int, outcome: StepOutcome): StepFinished {
        val carried = when (outcome) {
            is StepOutcome.Failed -> outcome.failure.takeUnless { fault == Fault.FailedStepHasNoFailureField }
            is StepOutcome.Warned -> outcome.failure.takeUnless { fault == Fault.WarnedStepHasNoFailureField }
            is StepOutcome.Passed -> PASSED_ANYWAY.takeIf { fault == Fault.PassedStepCarriesAFailure }
            is StepOutcome.Skipped -> null
        }
        return StepFinished(flowId, stepId, outcome, carried, consoleOutput = emptyList(), finishedAt = Instant.now())
    }

    /** A step's outcome: `Warned` for a `warn` step, `Failed` for any other that has a failure. The faults misreport it. */
    private fun outcomeOf(command: ScriptCommand, failure: Failure?, topLevelFail: Boolean): StepOutcome = when {
        failure == null -> outcomeWithoutFailure(command)
        topLevelFail -> outcomeOfATopLevelFail(failure)
        command.action == Action.Warn -> outcomeOfAWarn(failure)
        command.action == Action.Flaky -> outcomeOfAFailedAttempt(failure)
        command.action == Action.Loop || command.action == Action.Run -> outcomeOfAHolder(command, failure)
        else -> StepOutcome.Failed(failure)
    }

    private fun outcomeOfAWarn(failure: Failure): StepOutcome = when (fault) {
        Fault.WarnedStepReportsFailed -> StepOutcome.Failed(failure)
        Fault.WarnedStepReportsPassed -> StepOutcome.Passed
        else -> StepOutcome.Warned(failure)
    }

    private fun outcomeOfAFailedAttempt(failure: Failure): StepOutcome = when (fault) {
        Fault.FailedAttemptReportsWarned -> StepOutcome.Warned(failure)
        Fault.FailedAttemptReportsPassed -> StepOutcome.Passed
        else -> StepOutcome.Failed(failure)
    }

    /** The outcome of a loop or a subflow command when a step inside it failed. */
    private fun outcomeOfAHolder(command: ScriptCommand, failure: Failure): StepOutcome = when (fault) {
        Fault.ContainerReportsPassed -> StepOutcome.Passed
        Fault.ContainerReportsWarned -> StepOutcome.Warned(failure)
        Fault.ContainerCarriesAnotherFailure ->
            StepOutcome.Failed(ExpectationFailed(code = FailureCodes.EXPECTATION_FAILED, message = "Something inside line ${command.line} failed"))
        else -> StepOutcome.Failed(failure)
    }

    private fun outcomeWithoutFailure(command: ScriptCommand): StepOutcome {
        if (command.action == Action.Skip) return StepOutcome.Skipped("Line ${command.line} says to skip")
        val earlier = failedAttempt
        val retried = command.action == Action.Retry && earlier != null
        return if (fault == Fault.RetryStepReportsFailed && retried) StepOutcome.Failed(checkNotNull(earlier)) else StepOutcome.Passed
    }

    private fun outcomeOfATopLevelFail(failure: Failure): StepOutcome = when (fault) {
        Fault.ReportsFailedStepAsPassed -> StepOutcome.Passed
        Fault.ReportsFailedStepAsWarned -> StepOutcome.Warned(failure)
        Fault.ReportsFailedStepAsCancelled ->
            StepOutcome.Failed(Cancelled(code = FailureCodes.CANCELLED, message = "Nobody cancelled this step"))
        else -> StepOutcome.Failed(failure)
    }
}
