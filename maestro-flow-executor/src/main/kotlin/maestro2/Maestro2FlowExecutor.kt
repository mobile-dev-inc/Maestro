package maestro.flowexecutor.maestro2

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import maestro.Maestro
import maestro.ai.AIPredictionEngine
import maestro.ai.CloudAIPredictionEngine
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowExecutor
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.contract.id
import maestro.orchestra.ApplyConfigurationCommand
import maestro.orchestra.DefineVariablesCommand
import maestro.orchestra.MaestroCommand
import maestro.orchestra.Orchestra
import maestro.orchestra.util.Env.withEnv
import maestro.utils.artifacts.ArtifactManifest
import org.slf4j.LoggerFactory
import java.time.Instant
import kotlin.io.path.nameWithoutExtension

/**
 * The flow executor for Maestro 2 flows: the existing YAML parser and `Orchestra` behind the
 * [FlowExecutor] contract. Its device is a connected [Maestro], which the caller keeps.
 *
 * It adds no behaviour of its own to a flow. It loads the flow with the parser, executes it with one
 * `Orchestra`, and translates what `Orchestra` reports into the contract's events and result. This is the one
 * place where `MaestroCommand` objects and Maestro 2's exception classes stop.
 *
 * What it decides where the contract leaves a choice:
 *
 * - **Steps.** Each command written in a file gets a step each time it executes. The commands the parser
 *   inserts, one that applies the flow's config and one that defines variables for each `env`, get no step
 *   and no command id. A `repeat`, a `retry` and a `runFlow` get one step, which is the parent of the steps
 *   inside it. A `retry` gets one step however many attempts it makes, and the steps of every attempt are
 *   inside it. A hook gets no step.
 * - **Outcomes.** A command that fails ends the flow, and its step is `Failed`. An `optional` command that
 *   fails is `Warned`, with the failure it would have had. A command whose `when` is false, or a `repeat`
 *   that makes no pass, is `Skipped`. Within a `retry`, the steps of an attempt that failed stay `Failed`
 *   even when a later attempt passes.
 * - **Failures.** Mapped from what Maestro 2 throws: see [Failures].
 * - **Capture options.** Maestro 2 has one switch for a screenshot at every step and a recording of the
 *   screen together, and always captures device logs. So [FlowOptions.screenshotEveryStep] and
 *   [FlowOptions.recordScreen] each turn on both, and [FlowOptions.captureDeviceLogs] changes nothing: an
 *   execution may capture more than was asked for, never less.
 * - **The app id option.** [FlowOptions.appId] is used when the flow's own `appId` is blank. It is what
 *   `FlowStarted` reports and what crash reports are collected for. A Maestro 2 flow does not load without an
 *   `appId` or a `url`, and commands such as `launchApp` take the flow's when the flow is loaded, so the
 *   option does not reach them.
 * - **A script proxy that cannot be used.** [FlowOptions.scriptHttpProxy] must be an `http` URI with a host
 *   and a port. With any other, a flow that loads reports `FlowStarted` and then ends with the verdict
 *   `Errored` and an [InternalError] that says what is wrong with the URI. No command executes. The mistake
 *   is the caller's and not the flow's, so the verdict is not `Failed`.
 * - **An `env` that does not evaluate.** It fails the flow, as it does for `maestro test`, with the failure
 *   the expression gave and no step for it. For the flow's own `env`, neither the `onFlowStart` hook nor the
 *   commands execute, and the `onFlowComplete` hook does. For the `env` of a `runFlow` or a `retry`, that
 *   command fails and nothing inside it executes.
 * - **Listeners.** `Orchestra` reports through callbacks that cannot suspend, so a listener is awaited by
 *   blocking inside the callback: see [EventSender.sendBlocking].
 *
 * What it never does, though `Orchestra` can: continue after a failed command, pause, or read the shell's
 * environment. The env a flow sees is [FlowOptions.env], the flow's own `env`, and `MAESTRO_FILENAME`.
 *
 * An instance holds only its settings. `readFlow` and `execute` load the flow afresh each time and share
 * nothing, so one instance can be used for many flows, one execution after another. Two executions must not
 * overlap in one JVM, with one instance or with two: while a flow executes, `Orchestra` captures everything
 * the process logs into that flow's `maestro.log`, and a second flow at the same time would log into it too.
 *
 * @param lookupTimeoutMs how long a command waits for an element to appear, as `Orchestra` takes it.
 * @param optionalLookupTimeoutMs the same for an element whose absence is not a failure, such as in a `when`.
 * @param apiKey the key the AI commands (`assertWithAI` and the others) call their service with. Without
 * a key and without [aiPredictionEngine], such a command fails as a flow that cannot be executed as written.
 * @param aiPredictionEngine what the AI commands ask, in place of the service [apiKey] is for.
 */
class Maestro2FlowExecutor(
    private val lookupTimeoutMs: Long = ORCHESTRA_LOOKUP_TIMEOUT_MS,
    private val optionalLookupTimeoutMs: Long = ORCHESTRA_OPTIONAL_LOOKUP_TIMEOUT_MS,
    private val apiKey: String? = null,
    private val aiPredictionEngine: AIPredictionEngine? = null,
) : FlowExecutor<Maestro> {

    override fun readFlow(flowFile: FlowFile): FlowInfo = FlowLoader.load(flowFile).info

    override suspend fun execute(
        flowFile: FlowFile,
        device: Maestro,
        options: FlowOptions,
        listeners: List<FlowListener>,
    ): FlowExecutionResult {
        val execution = Execution(flowFile, options, EventSender(listeners))

        @Suppress("TooGenericExceptionCaught") // A flow that cannot be loaded for any reason is a result, not an exception.
        val flow = try {
            FlowLoader.load(flowFile)
        } catch (invalid: InvalidFlowException) {
            return execution.end(FlowInvalid(FailureCodes.FLOW_INVALID, invalid.message.orEmpty(), diagnostics = invalid.diagnostics))
        } catch (unexpected: Throwable) {
            return execution.end(execution.failures.of(unexpected))
        }
        return execution.run(flow, device)
    }

    /** One call of [execute]: everything that is kept while it runs. */
    private inner class Execution(private val flowFile: FlowFile, private val options: FlowOptions, private val events: EventSender) {

        private val flowId = flowFile.id
        private val bundle = ArtifactBundle(options.outputDir)
        val failures = Failures()

        suspend fun run(flow: LoadedFlow, device: Maestro): FlowExecutionResult {
            val appId = flow.info.appId?.takeIf { it.isNotBlank() } ?: options.appId
            // An app id with nothing to evaluate is known before Orchestra says so.
            val tracker =
                StepTracker(flowId, flow.info, flow.written, appId?.takeUnless { "\${" in it }, failures, events)

            val unusableProxy = options.scriptHttpProxy?.let { ScriptHttpProxy.problemWith(it) }
            if (unusableProxy != null) {
                tracker.startFlow()
                return end(InternalError(FailureCodes.INTERNAL_ERROR, unusableProxy), tracker)
            }

            var result: Orchestra.FlowResult? = null
            var thrown: Throwable? = null
            @Suppress("TooGenericExceptionCaught") // Whatever Orchestra throws becomes the result. Only a cancel is rethrown, below.
            try {
                result = orchestra(device, flow, tracker).runFlow(commandsToExecute(flow))
            } catch (caught: Throwable) {
                thrown = caught
            }
            // Orchestra can return a failed result where it should rethrow a cancel, so the coroutine is asked.
            val cancelled = !currentCoroutineContext().isActive

            // The caller's cancel must not interrupt what is left: the open steps, the files and FlowFinished.
            val ended = withContext(NonCancellable) {
                val failure = decidingFailure(cancelled, thrown, result, tracker)
                tracker.startFlow()
                tracker.finishOpenSteps(failure ?: InternalError(FailureCodes.INTERNAL_ERROR, "The step was still open when the flow passed"))
                end(failure, tracker, result)
            }
            if (cancelled) {
                (thrown as? CancellationException)?.let { throw it }
                currentCoroutineContext().ensureActive()
            }
            return ended
        }

        /**
         * Writes the manifest if `Orchestra` did not, announces the files not announced yet, sends
         * `FlowFinished` and gives the result. Every execution ends here, also one whose flow did not load.
         */
        suspend fun end(failure: Failure?, tracker: StepTracker? = null, result: Orchestra.FlowResult? = null): FlowExecutionResult =
            withContext(NonCancellable) {
                val manifest = announceRemainingFiles(tracker, result)
                val ended = FlowExecutionResult(Failures.verdictOf(failure), failure, manifest)
                events.send(FlowFinished(flowId, ended, Instant.now()))
                ended
            }

        /**
         * Gives the manifest, and announces every file it lists that was not announced while the flow ran.
         * Whatever goes wrong with the output directory here is logged and does not end the execution:
         * `FlowFinished` is still sent and `execute` still returns. The result then carries the manifest as
         * far as it could be read, or an empty one.
         */
        private suspend fun announceRemainingFiles(tracker: StepTracker?, result: Orchestra.FlowResult?): ArtifactManifest {
            var manifest = ArtifactManifest()
            @Suppress("TooGenericExceptionCaught") // Reading a directory fails in more ways than IOException, and none may escape.
            try {
                manifest = bundle.manifest()
                val stepOfFile = stepsOfFiles(tracker, result)
                for ((relativePath, entry) in bundle.listedFiles(manifest)) {
                    if (tracker != null && relativePath in tracker.announced) continue
                    events.send(ArtifactWritten(flowId, stepOfFile[relativePath], entry.kind, relativePath))
                }
            } catch (unreadable: Exception) {
                logger.warn("Could not read the output directory {} of flow {} to its end", options.outputDir, flowId, unreadable)
            }
            return manifest
        }

        private fun orchestra(device: Maestro, flow: LoadedFlow, tracker: StepTracker) = Orchestra(
            maestro = device,
            artifactsDir = options.outputDir,
            // Maestro 2's one switch covers both. Device logs are captured whatever the options say.
            captureFullArtifacts = options.screenshotEveryStep || options.recordScreen,
            listeners = listOf(tracker),
            lookupTimeoutMs = lookupTimeoutMs,
            optionalLookupTimeoutMs = optionalLookupTimeoutMs,
            httpClient = options.scriptHttpProxy?.let { ScriptHttpProxy.client(it) },
            scope = flow.scope,
            onCommandFailed = ::onCommandFailed,
            onStepScreenshotCaptured = tracker::onStepScreenshot,
            apiKey = apiKey,
            // Orchestra builds the engine for the key itself only when it is given none.
            AIPredictionEngine = aiPredictionEngine ?: apiKey?.let { CloudAIPredictionEngine(it) },
        )

        /**
         * A failed command always ends the flow: the contract has no way to carry on after one.
         *
         * For a command of the flow, `Orchestra` ends the flow when it is told to. For the command the parser
         * inserted to define an `env`, it ignores that answer and goes on with variables that were never
         * defined. Throwing the failure from here is what ends the flow, and it is what `maestro test` does
         * for an `env` that does not evaluate. For a flow's own `env`, `Orchestra` then executes neither the
         * `onFlowStart` hook nor the commands, executes the `onFlowComplete` hook, and throws the failure. For
         * the `env` of a `runFlow` or a `retry`, nothing inside the command executes and the command fails with
         * it.
         */
        @Suppress("UnusedParameter") // The signature is Orchestra's.
        private fun onCommandFailed(index: Int, command: MaestroCommand, error: Throwable): Orchestra.ErrorResolution {
            if (command.asCommand() is DefineVariablesCommand) throw error
            return Orchestra.ErrorResolution.FAIL
        }

        /**
         * The commands given to `Orchestra`: the flow's own, with the external env in front of them.
         *
         * The executor adds one variable, `MAESTRO_FILENAME`, as every way of running a Maestro 2 flow does.
         * With [FlowOptions.lines], only the top-level commands that start on those lines stay, and the hooks
         * are taken off the config. The commands the parser inserted stay, so the config still applies and the
         * flow's variables are still defined.
         */
        private fun commandsToExecute(flow: LoadedFlow): List<MaestroCommand> {
            val lines = options.lines
            val commands = flow.commands.mapNotNull { command ->
                val config = command.applyConfigurationCommand
                when {
                    config != null -> MaestroCommand(config.withOptions(lines != null))
                    command.asCommand() is DefineVariablesCommand -> command
                    lines == null || command.sourceInfo?.startLine in lines -> command
                    else -> null
                }
            }
            return commands.withEnv(options.env + ("MAESTRO_FILENAME" to flowFile.path.nameWithoutExtension))
        }

        /** The config with the app id option filled in where the flow has none, and without its hooks when only some lines execute. */
        private fun ApplyConfigurationCommand.withOptions(withoutHooks: Boolean): ApplyConfigurationCommand {
            val appId = config.appId?.takeIf { it.isNotBlank() } ?: options.appId
            val hooksOff = if (withoutHooks) config.copy(onFlowStart = null, onFlowComplete = null) else config
            return copy(config = hooksOff.copy(appId = appId))
        }

        /**
         * The failure that decides the verdict, or null when the flow passed.
         *
         * `Orchestra` ends a flow in three ways. It returns a result, and for a failed one the failure is that
         * of the first top-level step that failed. It throws, for a device that went away, an app crash, or
         * something it did not expect. Or the caller cancelled, which it reports either way.
         */
        private fun decidingFailure(cancelled: Boolean, thrown: Throwable?, result: Orchestra.FlowResult?, tracker: StepTracker): Failure? {
            val stepFailure = tracker.firstTopLevelFailure ?: tracker.insertedCommandFailure
            return when {
                cancelled -> Failures.cancelled()
                // A cancellation nobody asked for is a timeout somewhere inside, not the caller stopping the flow.
                thrown is CancellationException ->
                    InternalError(FailureCodes.INTERNAL_ERROR, "The execution was cancelled from inside: ${thrown.message}")
                thrown != null -> failures.of(thrown, stepFailure)
                result?.success == true -> null
                // Orchestra swallows a cancellation thrown by a command when nobody cancelled, and returns this.
                else -> stepFailure ?: InternalError(
                    FailureCodes.INTERNAL_ERROR,
                    "The flow ended with no failure reported for any command. A timeout inside a call to the device ends a flow this way",
                )
            }
        }

        /**
         * The step each file belongs to, for the files `Orchestra` names a command for. It keeps that per
         * sequence number: in the result it returns, and in `commands.json` when it threw instead.
         */
        private fun stepsOfFiles(tracker: StepTracker?, result: Orchestra.FlowResult?): Map<String, Int> {
            if (tracker == null) return emptyMap()
            val sequenceNumbers = result?.debugOutput?.executedSteps
                ?.flatMap { step -> step.artifacts.map { it.path to step.sequenceNumber } }?.toMap()
                ?: bundle.sequenceNumbersOfFiles()
            return sequenceNumbers.mapNotNull { (path, sequenceNumber) ->
                tracker.stepOf(sequenceNumber)?.let {
                    path to it
                }
            }.toMap()
        }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(Maestro2FlowExecutor::class.java)

        // Orchestra's own defaults. It has them as literals in its constructor, so they are repeated here.
        const val ORCHESTRA_LOOKUP_TIMEOUT_MS = 17_000L
        const val ORCHESTRA_OPTIONAL_LOOKUP_TIMEOUT_MS = 7_000L
    }
}
