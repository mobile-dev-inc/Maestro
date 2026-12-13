package maestro.cli.engineapi

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import maestro.MaestroException
import maestro.cli.report.FlowAIOutput
import maestro.cli.runner.MaestroCommandRunner
import maestro.cli.runner.resultview.ResultView
import maestro.cli.runner.resultview.UiState
import maestro.cli.view.ErrorViewUtils
import maestro.orchestra.debug.FlowDebugOutput
import maestro.orchestra.util.Env.withDefaultEnvVars
import maestro.orchestra.util.Env.withEnv
import maestro.orchestra.yaml.YamlCommandReader
import maestro.utils.TempFileHandler
import java.io.File

/**
 * The `run` method: runs one flow on one device, and says how it went.
 *
 * The flow is `flow`, a file, or `yaml`, the text of one. `env` is what the flow is given, to which this
 * engine adds what it knows of the run itself, such as `MAESTRO_FILENAME`.
 *
 * It answers `status`, `passed` or `failed`, and `duration_ms`. A flow that failed has an `error`: its
 * `message`, and a `detail` when there is more to tell a person than the message does, which is then to be
 * shown in its place. A flow that cannot be read has failed too. The request itself fails when the device
 * cannot be connected to.
 *
 * While the flow runs, `flow` and `command` events say what it is doing (see [FlowEvents]), and `action`
 * events what is done to the screen (see [ActionReportingDriver]).
 */
internal object RunMethod {

    fun run(sessions: DeviceSessions, params: JsonObject, emit: EngineApiEmit): JsonObject {
        val deviceId = params.device()
        val flow = params.optionalFile("flow")
        val yaml = params.string("yaml")
        if ((flow == null) == (yaml == null)) throw EngineApiError("One of `flow` and `yaml` is required")
        val env = params.stringMap("env")

        TempFileHandler().use { temp ->
            val flowFile = flow ?: temp.createTempFile("maestro-flow", ".yaml").also { it.writeText(yaml.orEmpty()) }
            return try {
                sessions.withSession(deviceId) { session -> run(session, flowFile, env, emit) }
            } catch (e: Exception) {
                throw EngineApiError("Failed to run flow: ${e.message}")
            }
        }
    }

    private fun run(
        session: DeviceSessions.Session,
        flowFile: File,
        env: Map<String, String>,
        emit: EngineApiEmit,
    ): JsonObject {
        val startedAt = System.currentTimeMillis()
        val failure = try {
            val commands = YamlCommandReader.readCommands(flowFile.toPath())
            val flowName = YamlCommandReader.getConfig(commands)?.name ?: flowFile.nameWithoutExtension
            val events = FlowEvents(emit)
            events.flow(flowName, commands)

            val debugOutput = FlowDebugOutput()
            val aiOutput = FlowAIOutput(flowName = flowName, flowFile = flowFile)
            val result = try {
                session.reportingActions({ emit("action", it) }) {
                    runBlocking {
                        MaestroCommandRunner.runCommands(
                            flowName = flowName,
                            maestro = session.maestro,
                            device = null,
                            view = NoView,
                            commands = commands.withEnv(env.withDefaultEnvVars(flowFile, session.deviceId)),
                            debugOutput = debugOutput,
                            aiOutput = aiOutput,
                            listener = events,
                        )
                    }
                }
            } finally {
                // The runner keeps what an AI command looked at, as a file for a report. None is made here,
                // and this process may run many flows, so the file is not left behind.
                aiOutput.screenOutputs.forEach { it.screenshotPath.delete() }
            }
            if (result.success) null else failure(debugOutput.exception ?: IllegalStateException("The flow failed"))
        } catch (e: Exception) {
            failure(e)
        }

        return buildJsonObject {
            put("status", if (failure == null) "passed" else "failed")
            put("duration_ms", System.currentTimeMillis() - startedAt)
            if (failure != null) {
                putJsonObject("error") {
                    put("message", failure.message)
                    failure.detail?.let { put("detail", it) }
                }
            }
        }
    }

    private class Failure(val message: String, val detail: String?)

    private fun failure(e: Exception): Failure {
        val message = e.message ?: e.toString()
        val more = when (e) {
            is MaestroException.AssertionFailure -> e.debugMessage
            is MaestroException.HideKeyboardFailure -> e.debugMessage
            is MaestroException.DriverTimeout -> e.debugMessage
            else -> null
        }
        val detail = if (more != null) "$message\n\n$more" else ErrorViewUtils.exceptionToMessage(e)
        return Failure(message, detail.takeUnless { it == message })
    }

    /** What a run is doing goes out as events, and is drawn by whoever reads them. */
    private object NoView : ResultView {
        override fun setState(state: UiState) = Unit
    }
}
