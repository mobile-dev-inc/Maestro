package maestro.cli.engineapi

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import maestro.cli.mcp.McpMaestroSessionManager
import maestro.cli.mcp.viewer.McpViewerOrchestra
import maestro.cli.util.WorkingDirectory
import maestro.orchestra.Orchestra
import maestro.orchestra.error.ValidationError
import maestro.orchestra.util.Env.withDefaultEnvVars
import maestro.orchestra.util.Env.withEnv
import maestro.orchestra.util.Env.withInjectedShellEnvVars
import maestro.orchestra.workspace.WorkspaceExecutionPlanner
import maestro.orchestra.workspace.WorkspaceExecutionPlanner.ExecutionPlan
import maestro.orchestra.workspace.WorkspaceExecutionPlanner.FlowSequence
import maestro.orchestra.yaml.YamlCommandReader
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * The `run` method: runs flows on a device and reports what happened.
 *
 * What to run is one of `yaml` (a flow, inline), `files` (flow files) or `dir` (a directory of flows, narrowed
 * by `include_tags` and `exclude_tags`). `env` is given to every flow.
 */
internal object RunMethod {

    fun run(sessions: McpMaestroSessionManager, params: JsonObject): JsonObject {
        val deviceId = params.device()
        val env = params["env"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()

        val executable = try {
            resolveExecutable(params)
        } catch (e: FlowInputException) {
            throw EngineApiError(e.message ?: "Invalid input")
        } catch (e: ValidationError) {
            throw EngineApiError(e.message ?: "Invalid workspace")
        }

        val result = try {
            sessions.withSession(
                deviceId = deviceId,
            ) { session ->
                val orchestra = McpViewerOrchestra.create(session.maestro)
                when (executable) {
                    is Executable.Inline -> runInline(deviceId, orchestra, executable.yaml, env)
                    is Executable.Plan -> runPlan(deviceId, orchestra, executable.plan, env)
                }
            }
        } catch (e: Exception) {
            throw EngineApiError("Failed to run flow: ${e.message}")
        }

        return buildJsonObject {
            put("success", result.success)
            put("output", result.payload)
        }
    }

    private fun resolveExecutable(params: JsonObject): Executable {
        val yaml = params.string("yaml")
        val files = params["files"]?.jsonArray?.map { File(it.jsonPrimitive.content) }
        val dir = params.string("dir")
        return when {
            yaml != null -> Executable.Inline(yaml)
            files != null -> Executable.Plan(
                ExecutionPlan(
                    flowsToRun = resolveFiles(files),
                    sequence = FlowSequence(emptyList()),
                )
            )
            dir != null -> Executable.Plan(
                planDirectory(
                    dir = File(dir),
                    includeTags = params["include_tags"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList(),
                    excludeTags = params["exclude_tags"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList(),
                )
            )
            else -> throw FlowInputException("One of `yaml`, `files`, or `dir` is required")
        }
    }

    private fun runInline(
        deviceId: String,
        orchestra: Orchestra,
        yaml: String,
        env: Map<String, String>,
    ): RunResult {
        val envWithShell = env.withInjectedShellEnvVars()
        val tempFile = Files.createTempFile("maestro-flow", ".yaml").toFile()
        return try {
            tempFile.writeText(yaml)
            val commands = YamlCommandReader.readCommands(tempFile.toPath())
            val finalEnv = envWithShell.withDefaultEnvVars(tempFile, deviceId)
            runBlocking { orchestra.runFlow(commands.withEnv(finalEnv)) }
            RunResult(
                payload = buildJsonObject {
                    put("success", true)
                    put("device_id", deviceId)
                    put("commands_executed", commands.size)
                    put("message", "Flow executed successfully")
                    if (envWithShell.isNotEmpty()) putEnv("env_vars", envWithShell)
                },
                success = true,
            )
        } finally {
            tempFile.delete()
        }
    }

    private fun runPlan(
        deviceId: String,
        orchestra: Orchestra,
        plan: ExecutionPlan,
        env: Map<String, String>,
    ): RunResult {
        val envWithShell = env.withInjectedShellEnvVars()
        val results = mutableListOf<FlowResult>()

        // Sequence flows run first, matching `maestro test` CLI semantics.
        // Abort sequence on failure unless `continueOnFailure` is set.
        val continueSequenceOnFailure = plan.sequence.continueOnFailure ?: true
        for (flow in plan.sequence.flows) {
            val result = runSingleFlow(deviceId, orchestra, flow, envWithShell)
            results += result
            if (result is FlowResult.Failure && !continueSequenceOnFailure) break
        }

        plan.flowsToRun.forEach { flow ->
            results += runSingleFlow(deviceId, orchestra, flow, envWithShell)
        }

        val allOk = results.all { it is FlowResult.Success }
        val totalCommands = results.filterIsInstance<FlowResult.Success>().sumOf { it.commandCount }

        val payload = buildJsonObject {
            put("success", allOk)
            put("device_id", deviceId)
            put("total_flows", results.size)
            put("total_commands_executed", totalCommands)
            putJsonArray("results") {
                results.forEach { result ->
                    addJsonObject {
                        put("file", result.file)
                        put("success", result is FlowResult.Success)
                        when (result) {
                            is FlowResult.Success -> {
                                put("commands_executed", result.commandCount)
                                put("message", "Flow executed successfully")
                            }
                            is FlowResult.Failure -> {
                                put("error", result.error)
                                put("message", "Flow execution failed")
                            }
                        }
                    }
                }
            }
            if (envWithShell.isNotEmpty()) putEnv("env_vars", envWithShell)
            put(
                "message",
                if (allOk) "All flows executed successfully" else "Some flows failed to execute",
            )
        }
        return RunResult(payload = payload, success = allOk)
    }

    private fun runSingleFlow(
        deviceId: String,
        orchestra: Orchestra,
        flow: Path,
        envWithShell: Map<String, String>,
    ): FlowResult {
        val file = flow.toFile()
        return try {
            val commands = YamlCommandReader.readCommands(flow)
            val finalEnv = envWithShell.withDefaultEnvVars(file, deviceId)
            runBlocking { orchestra.runFlow(commands.withEnv(finalEnv)) }
            FlowResult.Success(file.absolutePath, commands.size)
        } catch (e: Exception) {
            FlowResult.Failure(file.absolutePath, e.message ?: "Unknown error")
        }
    }

    private fun resolveFiles(inputs: List<File>): List<Path> {
        val resolved = inputs.map { WorkingDirectory.resolve(it) }
        val missing = resolved.filter { !it.exists() }
        if (missing.isNotEmpty()) {
            throw FlowInputException(
                "Files not found: ${missing.joinToString(", ") { it.absolutePath }}"
            )
        }
        return resolved.map { it.toPath().toAbsolutePath() }
    }

    private fun planDirectory(
        dir: File,
        includeTags: List<String>,
        excludeTags: List<String>,
    ): ExecutionPlan = WorkspaceExecutionPlanner.plan(
        input = setOf(WorkingDirectory.resolve(dir).toPath().toAbsolutePath()),
        includeTags = includeTags,
        excludeTags = excludeTags,
        config = null,
    )

    private fun JsonObjectBuilder.putEnv(key: String, env: Map<String, String>) {
        putJsonObject(key) { env.forEach { (k, v) -> put(k, v) } }
    }

    private data class RunResult(val payload: JsonObject, val success: Boolean)

    private sealed interface Executable {
        data class Inline(val yaml: String) : Executable
        data class Plan(val plan: ExecutionPlan) : Executable
    }

    private sealed interface FlowResult {
        val file: String

        data class Success(override val file: String, val commandCount: Int) : FlowResult
        data class Failure(override val file: String, val error: String) : FlowResult
    }

    private class FlowInputException(message: String) : RuntimeException(message)
}
