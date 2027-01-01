package maestro.flowexecutor.maestro3.executor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.runInterruptible
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.id
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
import maestro.flowexecutor.maestro3.commands.Scripts
import maestro.flowexecutor.maestro3.commands.withoutExtension
import maestro.flowexecutor.maestro3.interpreter.ArtifactSink
import maestro.flowexecutor.maestro3.interpreter.Caps
import maestro.flowexecutor.maestro3.interpreter.Clock
import maestro.flowexecutor.maestro3.interpreter.Events
import maestro.flowexecutor.maestro3.interpreter.Interpreter
import maestro.flowexecutor.maestro3.interpreter.StepDevice
import maestro.flowexecutor.maestro3.interpreter.cancelledByCaller
import maestro.flowexecutor.maestro3.interpreter.capped
import maestro.flowexecutor.maestro3.interpreter.cutOffUnless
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
 * @param listeners the caller's listeners, in the order given.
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
    /** The clock of the ports [execute] was given. Until then it is the one this execution was made with. */
    private var clock: Clock = clock

    private val log = ExecutionLog { this.clock.now() }

    /** The one way to the listeners, for the interpreter and for the artifact writer. */
    private val events: Events by lazy { Events(flowFile.id, listeners, { this.clock.now() }, log::line) }

    /**
     * The ports of this execution: the device, the script engine, reading a script's uploads through the
     * workspace's files, the clock, and the artifact writer over the output directory.
     *
     * The last thing the artifact writer does before the manifest is write the log, so the log is complete,
     * listed and announced whenever there is a manifest, also for a flow that does not load.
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
        ArtifactWriter(options.outputDir) { stepId, kind, relativePath ->
            events.artifactWritten(stepId, kind, relativePath)
        }.also { writer ->
            writer.beforeManifest {
                writer.write(stepId = null, ArtifactKind.MAESTRO_LOG, ArtifactFormat.TXT, MAESTRO_LOG_NAME, log.text().toByteArray())
            }
        }
    }

    /**
     * Executes the flow through [ports]. A flow that does not load sends no `FlowStarted`, and ends `Failed`
     * with every problem found. The script engine of [ports] is what checks each script in the flow as it loads.
     * An option that cannot be used ends the execution before that, with the flow not loaded.
     *
     * Nothing is thrown from here but the caller's own cancel: a throw where no step is open is the execution's
     * failure, an `InternalError`, and the rest of the ending follows it.
     *
     * The caller has cancelled when the job this is called in is cancelled, and that is asked once, when the
     * script engine has been closed. The execution then ends `Cancelled` whatever else failed, and once
     * `FlowFinished` has been sent the caller's cancellation is thrown on. A cancel that lands later than that
     * changes nothing here: the result is returned, and the caller's coroutine ends as any cancelled one does.
     *
     * The script engine is closed once the flow has ended, whether or not it loaded, and before the artifacts are
     * finished. A close blocks its thread, so it is made where a thread may block and an interrupt can end it,
     * and it is cut off at its cap.
     */
    suspend fun execute(ports: ExecutionPorts = this.ports, caps: Caps = Caps()): FlowExecutionResult {
        clock = ports.clock
        val job = currentCoroutineContext().job
        val executed = unlessItThrows("executing the flow") { executed(ports, caps, job) }
        val closed = unlessItThrows("closing the script engine") {
            val closed = capped(caps.closeScriptsMs) { runInterruptible(Dispatchers.IO) { ports.scripts.close() } }
            cutOffUnless(closed, "Closing the script engine", caps.closeScriptsMs)
        }
        val cancelled = job.isCancelled
        val result = ended(if (cancelled) cancelledByCaller() else executed ?: closed, ports.artifacts, caps)
        if (cancelled) job.ensureActive()
        return result
    }

    /** The failure the execution ended with, if any: an option that cannot be used, and else what the flow came to. */
    private suspend fun executed(ports: ExecutionPorts, caps: Caps, job: Job): Failure? = refusedOption() ?: loadedAndExecuted(ports, caps, job)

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
     * The flow, loaded and executed through [ports], and the failure it ended with, if any.
     *
     * @param job the job of the execution: the caller has cancelled when it is cancelled.
     */
    private suspend fun loadedAndExecuted(ports: ExecutionPorts, caps: Caps, job: Job): Failure? =
        when (val loaded = Loader(ports.scripts).load(flowFile)) {
            is LoadResult.Loaded ->
                Interpreter(ports.device, ports.scripts, ports.artifacts, events, caps).execute(loaded.flow, options, baseEnv(), job)
            is LoadResult.Invalid -> FlowInvalid(
                code = FailureCodes.FLOW_INVALID,
                message = "The flow does not load",
                detail = loaded.diagnostics.joinToString("\n") { "${it.file}:${it.line}: ${it.message}" },
                diagnostics = loaded.diagnostics,
            )
        }

    /**
     * The end of every execution: the artifacts are finished, which writes the manifest, and `FlowFinished` is
     * sent with the result.
     *
     * Finishing is cut off at its cap, and it may throw. The manifest is written all the same, by this
     * execution's own writer, with what was collected by then.
     *
     * @param failure what failed before this, which what fails here does not replace.
     */
    private suspend fun ended(failure: Failure?, artifacts: ArtifactSink, caps: Caps): FlowExecutionResult {
        var finished: ArtifactManifest? = null
        val notFinished = unlessItThrows("finishing the artifacts") {
            finished = capped(caps.finishArtifactsMs) { artifacts.finish() }
            cutOffUnless(finished, "Finishing the artifacts", caps.finishArtifactsMs)
        }
        val deciding = failure ?: notFinished
        val result = FlowExecutionResult(verdictOf(deciding), deciding, finished ?: writer.writeManifestOnly())
        events.flowFinished(result)
        return result
    }

    /**
     * The failure [work] ended with, or the `InternalError` that anything it throws is. No step is open where
     * this is used, so there is no step to fail: this is what keeps a throw there from coming out of [execute].
     *
     * @param doing what [work] does, for the failure's message.
     */
    private suspend fun unlessItThrows(doing: String, work: suspend () -> Failure?): Failure? =
        @Suppress("TooGenericExceptionCaught") // Whatever is thrown where no step is open is this execution's failure.
        try {
            work()
        } catch (thrown: Exception) {
            InternalError(
                code = FailureCodes.INTERNAL_ERROR,
                message = "Maestro failed while $doing, in a way it did not expect: $thrown",
                detail = thrown.stackTraceToString(),
            )
        }

    /** The variables the executor sets: the flow file's name, without its extension. */
    private fun baseEnv(): Map<String, String> = mapOf("MAESTRO_FILENAME" to withoutExtension(flowFile.path))
}

/** The failure of an execution whose caller set [option], which Maestro 3 has not built. */
private fun optionNotBuilt(option: String): InternalError =
    InternalError(Maestro3FailureCodes.OPTION_NOT_BUILT, "The option `$option` is not built yet in Maestro 3")

/** The name of the Maestro log, without its extension. The artifact writer decides where it goes. */
private const val MAESTRO_LOG_NAME = "maestro"
