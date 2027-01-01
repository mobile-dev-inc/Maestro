package maestro.flowexecutor.maestro3.executor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.id
import maestro.flowexecutor.maestro3.commands.COMMANDS_THAT_NEVER_TOUCH_THE_DEVICE
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
import maestro.flowexecutor.maestro3.commands.Scripts
import maestro.flowexecutor.maestro3.commands.withoutExtension
import maestro.flowexecutor.maestro3.interpreter.ArtifactSink
import maestro.flowexecutor.maestro3.interpreter.Caps
import maestro.flowexecutor.maestro3.interpreter.Clock
import maestro.flowexecutor.maestro3.interpreter.Events
import maestro.flowexecutor.maestro3.interpreter.Failures
import maestro.flowexecutor.maestro3.interpreter.Interpreter
import maestro.flowexecutor.maestro3.interpreter.StepDevice
import maestro.flowexecutor.maestro3.interpreter.capped
import maestro.flowexecutor.maestro3.interpreter.cutOffUnless
import maestro.flowexecutor.maestro3.interpreter.decidingFailure
import maestro.flowexecutor.maestro3.interpreter.verdictOf
import maestro.flowexecutor.maestro3.loader.LoadResult
import maestro.flowexecutor.maestro3.loader.Loader
import maestro.flowexecutor.maestro3.loader.WorkspaceFiles
import maestro.flowexecutor.maestro3.scriptengine.GraalScripts
import maestro.flowexecutor.maestro3.scriptengine.proxyProblem
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind
import maestro.utils.artifacts.ArtifactManifest

/** The interpreter's four interfaces, for one execution. */
internal data class ExecutionPorts(val device: StepDevice, val scripts: Scripts, val clock: Clock, val artifacts: ArtifactSink)

/**
 * One execution of one flow on one device: it loads the flow, executes it through the interpreter, and ends
 * with a result, a manifest and `FlowFinished`.
 *
 * Its ports are built once, as [ports], the first time they are asked for. Building them opens no file,
 * starts no script engine and cannot throw: whatever can fail happens inside [execute]. There is one clock, the
 * one in the ports [execute] is given: it stamps every event and every line of the log.
 *
 * @param listeners the caller's listeners, in the order given. They come after the ones the executor ships.
 * @param clock the clock [ports] holds.
 * @param device the device the flow is executed on.
 */
internal class FlowExecution(
    private val flowFile: FlowFile,
    private val options: FlowOptions,
    private val listeners: List<FlowListener>,
    clock: Clock,
    device: StepDevice,
) {
    /** The executor's own log of this execution. It is made when [execute] starts, with the clock of the ports it is given. */
    private lateinit var log: ExecutionLog

    /** The first `Error` anything threw, which [execute] throws on once the execution has ended. */
    private var error: Error? = null

    /**
     * The one way to the listeners, for the interpreter and for the artifact writer. It is made when [execute]
     * starts, with the clock of the ports it is given: the shipped listeners use the ports and the caps [execute]
     * is given.
     */
    private lateinit var events: Events

    /**
     * The ports of this execution: the device, the script engine, reading a script's uploads through the
     * workspace's files, the clock, and the artifact writer over the output directory.
     */
    val ports: ExecutionPorts by lazy {
        val workspaceFiles = WorkspaceFiles(flowFile.workspaceRoot)
        ExecutionPorts(
            device = device,
            scripts = GraalScripts(options.scriptHttpProxy, device.platform) { scope, reference ->
                workspaceFiles.readBytes(scope.mentioningFile, reference)
            },
            clock = clock,
            artifacts = writer,
        )
    }

    /**
     * The artifact writer of [ports]. The execution keeps it, so that it can write the manifest itself when
     * finishing the artifacts did not get that far, whatever the ports it is handed have over the writer.
     */
    private val writer: ArtifactWriter by lazy {
        ArtifactWriter(options.outputDir) { stepId, kind, relativePath -> events.artifactWritten(stepId, kind, relativePath) }
    }

    /**
     * Executes the flow through [ports]. A flow that does not load sends no `FlowStarted`, and ends `Failed`
     * with every problem found. The script engine of [ports] is what checks each script in the flow as it loads.
     * An option that cannot be used ends the execution before that, with the flow not loaded.
     *
     * No `Exception` is thrown from here but the caller's own cancel: a throw where no step is open is the
     * execution's failure, an `InternalError`, and the rest of the ending follows it.
     *
     * An `Error` is not made a failure, whoever threw it: a listener, a step, or anything else. The execution
     * still ends as any other does: the script engine is closed, the manifest is written and `FlowFinished` is
     * sent, with an `InternalError` for what the flow came to. The first `Error` is then thrown on.
     *
     * The caller has cancelled when the job this is called in is cancelled, and that is asked once, when the
     * script engine has been closed and the screenshot at the end was taken or not. The execution then ends
     * `Cancelled` whatever else failed, which the one
     * function that orders the failures decides, as it does for every other ending. Once
     * `FlowFinished` has been sent the caller's cancellation is thrown on. A cancel that lands later than that
     * changes nothing here: the result is returned, and the caller's coroutine ends as any cancelled one does.
     * Called where there is no job, the execution is one nobody can cancel.
     *
     * The executor's own listeners hear every event before any listener of the caller's does: evidence capture,
     * which asks the device of [ports] and writes to their artifact sink, and then the one that writes the log.
     * A call to a listener is kept from the caller's cancel, and what evidence capture asks of the device is
     * not: a cancel stops a capture that is in flight, and no capture starts after one.
     *
     * The screenshot of the screen as the flow left it is a stage of its own, once the script engine is closed.
     * It is the last thing a cancel can land in: one that does ends the device call, and the execution ends
     * `Cancelled` with no such screenshot. An `Exception` there is logged and changes nothing, as one a listener
     * throws: the screenshot is evidence, and the verdict is what the flow earned.
     *
     * The last thing the artifact writer does before the manifest is write the log, so the log is complete,
     * listed and announced whenever there is a manifest, also for a flow that does not load. It is never empty:
     * a flow that does not load has a line for that, and the last line of every log is how the flow ended. A
     * failure to finish the artifacts comes after the log is written, and is in the result and not in the log.
     * Writing that last line asks the clock, which is a port: a throw there is a failure like any other where no
     * step is open.
     *
     * The script engine is closed once the flow has ended, whether or not it loaded, and before the artifacts are
     * finished. A close blocks its thread, so it is made where a thread may block and an interrupt can end it,
     * and it is cut off at its cap.
     */
    suspend fun execute(ports: ExecutionPorts = this.ports, caps: Caps = Caps()): FlowExecutionResult {
        log = ExecutionLog(ports.clock)
        val job = currentCoroutineContext()[Job]
        val capture = suspend { askedOfTheDevice(job, caps.captureMs) { ports.device.captureScreen() } }
        val screenshot = suspend { askedOfTheDevice(job, caps.captureMs) { ports.device.captureScreenshot() } }
        val evidence = EvidenceCaptureListener(
            capture,
            screenshot,
            ports.artifacts,
            options.screenshotEveryStep,
            COMMANDS_THAT_NEVER_TOUCH_THE_DEVICE,
        )
        events = Events(flowFile.id, listOf(evidence, MaestroLogListener(log)) + listeners, ports.clock, log::line)
        val executed = unlessItThrows("executing the flow", { Failures(ofFlow = it) }) { executed(ports, caps, job) }
        val closed = unlessItThrows("closing the script engine", { it }) {
            val closed = capped(caps.closeScriptsMs) { runInterruptible(Dispatchers.IO) { ports.scripts.close() } }
            cutOffUnless(closed, "Closing the script engine", caps.closeScriptsMs)
        }
        val captured = unlessItThrows("capturing the screen at the end", { it }) {
            screenAtTheEndKept(evidence)
            null
        }
        val cancelled = job?.isCancelled == true
        val flowEnded = executed.then(closed).then(captured)
        val failed = flowEnded.then(
            unlessItThrows("writing the log's last line", { it }) {
                log.line(endedLine(decidingFailure(cancelled, flowEnded)))
                null
            },
        )
        writer.beforeManifest {
            writer.write(stepId = null, ArtifactKind.MAESTRO_LOG, ArtifactFormat.TXT, MAESTRO_LOG_NAME, log.text().toByteArray())
        }
        val result = ended(cancelled, failed, ports.artifacts, caps)
        error?.let { throw it }
        if (cancelled) job?.ensureActive()
        return result
    }

    /**
     * Has [evidence] keep the screenshot of the screen as the flow left it. It is evidence, so an `Exception`
     * from it is a listener's throw, whether the device or the write threw it: it is logged, by its type alone,
     * and the verdict is what it was.
     */
    private suspend fun screenAtTheEndKept(evidence: EvidenceCaptureListener) {
        @Suppress("TooGenericExceptionCaught") // Whatever evidence capture throws is a listener's throw, and changes nothing.
        try {
            evidence.captureAtTheEnd()
        } catch (thrown: Exception) {
            log.line("The screenshot at the end was not kept, which changes nothing: ${thrown.javaClass.name}")
        }
    }

    /**
     * What [ask] gives, which is null when the device could not give it, or null when the device was still being
     * asked after [capMs] and was cut off there, or when the caller cancelled before it answered. It is how a shipped listener asks the device: the call is
     * made in [job], so the caller's cancel ends it wherever it was asked from, a listener call included.
     * Once the caller has cancelled, nothing is asked at all.
     *
     * @param job the job of the execution, or null when it has none, and then only the cap ends the call.
     */
    private suspend fun <T : Any> askedOfTheDevice(job: Job?, capMs: Long, ask: suspend () -> T?): T? =
        if (job == null) {
            withTimeoutOrNull(capMs) { ask() }
        } else {
            try {
                withContext(job) { withTimeoutOrNull(capMs) { ask() } }
            } catch (ignoredCancel: CancellationException) {
                null
            }
        }

    /** What failed before the script engine was closed: an option that cannot be used, and else what failed in the flow. */
    private suspend fun executed(ports: ExecutionPorts, caps: Caps, job: Job?): Failures =
        refusedOption()?.let { Failures(ofFlow = it) } ?: loadedAndExecuted(ports, caps, job)

    /**
     * What is wrong with the options the caller gave, or null when the flow can be executed with them: an option
     * that is not built, or a proxy for script HTTP that cannot be used. It is the caller's mistake and not the
     * flow's, so it is asked before the flow is loaded: nothing of the flow is read, no `FlowStarted` is sent
     * and nothing is asked of the device.
     */
    private fun refusedOption(): InternalError? = when {
        options.recordScreen -> optionNotBuilt("recordScreen")
        options.captureDeviceLogs -> optionNotBuilt("captureDeviceLogs")
        else -> proxyProblem(options.scriptHttpProxy)?.let { problem ->
            InternalError(Maestro3FailureCodes.SCRIPT_PROXY_UNUSABLE, "The option `scriptHttpProxy` cannot be used: $problem")
        }
    }

    /**
     * The flow, loaded and executed through [ports], and what failed in it. Loading reads files and checks
     * scripts, so it is made where a thread may block, and a cancel interrupts it.
     *
     * @param job the job of the execution, if it has one: the caller has cancelled when it is cancelled.
     */
    private suspend fun loadedAndExecuted(ports: ExecutionPorts, caps: Caps, job: Job?): Failures =
        when (val loaded = runInterruptible(Dispatchers.IO) { Loader(ports.scripts).load(flowFile) }) {
            is LoadResult.Loaded ->
                Interpreter(ports.device, ports.scripts, ports.artifacts, events, caps).execute(loaded.flow, options, baseEnv(), job)
            is LoadResult.Invalid -> {
                log.line(notLoadedLine(loaded.diagnostics))
                Failures(
                    ofFlow = FlowInvalid(
                        code = FailureCodes.FLOW_INVALID,
                        message = "The flow does not load",
                        detail = loaded.diagnostics.joinToString("\n") { "${it.file}:${it.line}: ${it.message}" },
                        diagnostics = loaded.diagnostics,
                    ),
                )
            }
        }

    /**
     * The end of every execution: the artifacts are finished, which writes the manifest, and `FlowFinished` is
     * sent with the result.
     *
     * Finishing is cut off at its cap, and it may throw. The manifest is written all the same, by this
     * execution's own writer, with what was collected by then.
     *
     * @param cancelled whether the caller cancelled the execution.
     * @param failed what failed before this. What fails here comes after it, and replaces none of it.
     */
    private suspend fun ended(cancelled: Boolean, failed: Failures, artifacts: ArtifactSink, caps: Caps): FlowExecutionResult {
        var finished: ArtifactManifest? = null
        val notFinished = unlessItThrows("finishing the artifacts", { it }) {
            finished = capped(caps.finishArtifactsMs) { artifacts.finish() }
            cutOffUnless(finished, "Finishing the artifacts", caps.finishArtifactsMs)
        }
        val deciding = decidingFailure(cancelled, failed.then(notFinished))
        val result = FlowExecutionResult(verdictOf(deciding), deciding, finished ?: writer.writeManifestOnly())
        events.flowFinished(result)
        return result
    }

    /**
     * What [work] gives, or what [failed] makes of the `InternalError` that anything it throws is. No step is
     * open where this is used, so there is no step to fail: this is what keeps a throw there from coming out of
     * [execute]. An `Error` is kept as well, for [execute] to throw on once the execution has ended.
     *
     * @param doing what [work] does, for the failure's message.
     */
    private suspend fun <T> unlessItThrows(doing: String, failed: (InternalError) -> T, work: suspend () -> T): T =
        @Suppress("TooGenericExceptionCaught") // Whatever is thrown where no step is open is this execution's failure.
        try {
            work()
        } catch (thrown: Exception) {
            failed(unexpected(doing, thrown))
        } catch (thrown: Error) {
            error = error ?: thrown
            failed(unexpected(doing, thrown))
        }

    private fun unexpected(doing: String, thrown: Throwable): InternalError = InternalError(
        code = FailureCodes.INTERNAL_ERROR,
        message = "Maestro failed while $doing, in a way it did not expect: $thrown",
        detail = thrown.stackTraceToString(),
    )

    /** The variables the executor sets: the flow file's name, without its extension. */
    private fun baseEnv(): Map<String, String> = mapOf("MAESTRO_FILENAME" to withoutExtension(flowFile.path))
}

/** The failure of an execution whose caller set [option], which Maestro 3 has not built. */
private fun optionNotBuilt(option: String): InternalError =
    InternalError(Maestro3FailureCodes.OPTION_NOT_BUILT, "The option `$option` is not built yet in Maestro 3")

/**
 * The log's line for a flow that does not load: how many problems there are, and where each is with its code,
 * which is a fixed word. What a problem says is not in the log, since a message can quote the flow.
 */
private fun notLoadedLine(diagnostics: List<Diagnostic>): String {
    val places = diagnostics.joinToString { "${it.file.fileName}:${it.line} ${it.code}" }
    return "The flow does not load: ${diagnostics.size} problems, at $places"
}

/**
 * The log's last line: the verdict [deciding] gives and, when something failed, the failure's type and code. It
 * is how the flow ended, and says nothing of the artifacts, which are finished after the log is written.
 */
private fun endedLine(deciding: Failure?): String =
    "Flow ended: ${verdictOf(deciding)}" + deciding?.let { ", ${typeAndCode(it)}" }.orEmpty()

/** The name of the Maestro log, without its extension. The artifact writer decides where it goes. */
private const val MAESTRO_LOG_NAME = "maestro"
