package maestro.engine.api

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import maestro.MaestroException
import maestro.auth.ApiKey
import maestro.cli.report.FlowAIOutput
import maestro.cli.report.HtmlAITestSuiteReporter
import maestro.cli.report.TestDebugReporter
import maestro.cli.runner.MaestroCommandRunner
import maestro.cli.runner.resultview.ResultView
import maestro.cli.runner.resultview.UiState
import maestro.cli.view.ErrorViewUtils
import maestro.orchestra.debug.FlowDebugOutput
import maestro.orchestra.util.Env.withDefaultEnvVars
import maestro.orchestra.util.Env.withEnv
import maestro.orchestra.yaml.YamlCommandReader
import maestro.utils.TempFileHandler
import okio.sink
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The `run` method: runs one flow on one device, and says how it went.
 *
 * The flow is `flow`, a file, or `yaml`, the text of one. `env` is what the flow is given, to which this
 * engine adds what it knows of the run itself, such as `MAESTRO_FILENAME`. `artifacts` is a folder for the
 * files the run leaves. Without it, it leaves none. Which flows run, on which devices and in what order is
 * not this engine's to know: it is asked for one flow on one device.
 *
 * `recording` is a file to record the screen of the device to, from before the flow starts until it has
 * ended. The answer then has a `recording`: `started_at`, when it began, in milliseconds since 1970, and
 * `duration_ms`, how long it went on. A recording that cannot be made fails the request.
 *
 * It answers `status`, `passed` or `failed`, and `duration_ms`. A flow that failed has an `error`:
 * - `message`: what went wrong, in a line or a few.
 * - `command`: the `id` of the command it failed at, when it failed at one.
 * - `hint`: what may help, when there is something to say beside the message.
 * - `detail`: what went wrong as it reads best at a terminal, when that is not the message.
 *
 * A flow that cannot be read has failed too. The request itself fails when the device cannot be connected to.
 *
 * While the flow runs, `flow` and `command` events say what it is doing (see [FlowEvents]), and `action`
 * events what is done to the screen (see [ActionReportingDriver]).
 *
 * `options` are this engine's own. Some say how the device is connected to (see [DeviceSessions]). For the
 * run itself:
 * - `analyze`: keeps a picture of the screen for every command, for an analysis of the run.
 * - `ai_output`: a folder for what the AI commands of the flow found, as the `test` command leaves it.
 */
internal object RunMethod {

    private val logger = LoggerFactory.getLogger(RunMethod::class.java)

    /** What the AI commands found, by the folder it is kept in, so that the report of one flow can link to the others. */
    private val aiOutputs = ConcurrentHashMap<Path, MutableList<FlowAIOutput>>()

    fun run(sessions: DeviceSessions, params: JsonObject, emit: EngineApiEmit): JsonObject {
        val deviceId = params.device()
        val flow = params.optionalFile("flow")
        val yaml = params.string("yaml")
        if ((flow == null) == (yaml == null)) throw EngineApiError("One of `flow` and `yaml` is required")
        val options = params["options"] as? JsonObject ?: JsonObject(emptyMap())
        val recording = params.optionalFile("recording")
        val run = Run(
            env = params.stringMap("env"),
            artifacts = params.optionalFile("artifacts")?.toPath(),
            analyze = (options["analyze"] as? JsonPrimitive)?.booleanOrNull == true,
            aiOutput = options.optionalFile("ai_output")?.toPath(),
            emit = emit,
        )

        TempFileHandler().use { temp ->
            val flowFile = flow ?: temp.createTempFile("maestro-flow", ".yaml").also { it.writeText(yaml.orEmpty()) }
            return try {
                sessions.withSession(deviceId, options) { session ->
                    if (recording == null) run.of(flowFile, session) else recorded(session, recording) { run.of(flowFile, session) }
                }
            } catch (e: Exception) {
                throw EngineApiError(e.message ?: e.toString())
            }
        }
    }

    /** Records the screen of the device to [file] while [flow] runs, and adds to its answer when that was. */
    private fun recorded(session: DeviceSessions.Session, file: File, flow: () -> JsonObject): JsonObject {
        file.sink().use { out ->
            val recording = runBlocking { session.maestro.startScreenRecording(out) }
                ?: throw EngineApiError("Screen recording is already in progress on this device session")
            val startedAt = recording.startedAt
            var stoppedAt = startedAt
            // Stopping takes its time, which is none of the recording's.
            val answer = recording.use { flow().also { stoppedAt = Instant.now() } }
            return JsonObject(
                answer + ("recording" to buildJsonObject {
                    put("started_at", startedAt.toEpochMilli())
                    put("duration_ms", Duration.between(startedAt, stoppedAt).toMillis())
                })
            )
        }
    }

    private class Run(
        val env: Map<String, String>,
        val artifacts: Path?,
        val analyze: Boolean,
        val aiOutput: Path?,
        val emit: EngineApiEmit,
    ) {

        fun of(flowFile: File, session: DeviceSessions.Session): JsonObject {
            val startedAt = System.currentTimeMillis()
            val failure = try {
                val commands = YamlCommandReader.readCommands(flowFile.toPath())
                val flowName = YamlCommandReader.getConfig(commands)?.name ?: flowFile.nameWithoutExtension
                logger.info("Running flow $flowName")
                val events = FlowEvents(emit)
                events.flow(flowName, commands)

                val debugOutput = FlowDebugOutput()
                val ai = FlowAIOutput(flowName = flowName, flowFile = flowFile)
                val given = given(flowFile, session.deviceId)
                val result = try {
                    session.reportingActions({ emit("action", it) }) {
                        runBlocking {
                            MaestroCommandRunner.runCommands(
                                flowName = flowName,
                                maestro = session.maestro,
                                device = null,
                                view = NoView,
                                commands = commands.withEnv(given),
                                debugOutput = debugOutput,
                                aiOutput = ai,
                                // What the AI commands of a flow are answered with. The engine does nothing else with it.
                                apiKey = ApiKey.getToken(),
                                analyze = analyze,
                                artifactsDir = artifacts?.also { Files.createDirectories(it) },
                                listener = events,
                                // The log may be sent on with the run's files, and is no place for what a flow was given.
                                logMetadata = false,
                            )
                        }
                    }
                } finally {
                    keep(ai)
                }
                when {
                    result.success -> null
                    else -> debugOutput.exception?.let { atCommand(it, events.failedAt) } ?: Failure("The flow failed")
                }
            } catch (e: Exception) {
                Failure(
                    message = e.message ?: e.toString(),
                    detail = ErrorViewUtils.exceptionToMessage(e).takeUnless { it == e.message },
                )
            }

            return buildJsonObject {
                put("status", if (failure == null) "passed" else "failed")
                put("duration_ms", System.currentTimeMillis() - startedAt)
                if (failure != null) {
                    putJsonObject("error") {
                        put("message", failure.message)
                        failure.command?.let { put("command", it) }
                        failure.hint?.let { put("hint", it) }
                        failure.detail?.let { put("detail", it) }
                    }
                }
            }
        }

        /**
         * What the flow is given: [env], with what this engine knows of the run itself, the name of the file
         * and the device. A variable that flows count on and [env] leaves out gets the value it has in a run
         * of one flow on one device.
         */
        private fun given(flowFile: File, deviceId: String): Map<String, String> {
            val whenLeftOut = emptyMap<String, String>().withDefaultEnvVars()
            val ofThisRun = emptyMap<String, String>().withDefaultEnvVars(flowFile, deviceId) - whenLeftOut.keys
            return whenLeftOut + env + ofThisRun
        }

        /**
         * The runner keeps what an AI command looked at, as a file for a report. It goes where the caller
         * wants such reports. Where it wants none, the file is not left behind: this process may run many flows.
         */
        private fun keep(ai: FlowAIOutput) {
            if (aiOutput == null) {
                ai.screenOutputs.forEach { it.screenshotPath.delete() }
                return
            }
            if (ai.screenOutputs.isEmpty()) return
            Files.createDirectories(aiOutput)
            TestDebugReporter.saveSuggestions(listOf(ai), aiOutput)
            // The report of each flow links to those of the others, so all of them are written again.
            val all = aiOutputs.computeIfAbsent(aiOutput.toAbsolutePath().normalize()) { CopyOnWriteArrayList() }
            all += ai
            HtmlAITestSuiteReporter().report(all.toList(), aiOutput.toFile())
        }
    }

    private class Failure(val message: String, val command: String? = null, val hint: String? = null, val detail: String? = null)

    private fun atCommand(e: MaestroException, command: String?) = Failure(
        message = e.message,
        command = command,
        hint = when (e) {
            is MaestroException.AssertionFailure -> e.debugMessage
            is MaestroException.HideKeyboardFailure -> e.debugMessage
            is MaestroException.DriverTimeout -> e.debugMessage
            else -> null
        },
    )

    /** What a run is doing goes out as events, and is drawn by whoever reads them. */
    private object NoView : ResultView {
        override fun setState(state: UiState) = Unit
    }
}
