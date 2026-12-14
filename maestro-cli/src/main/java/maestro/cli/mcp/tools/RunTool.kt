package maestro.cli.mcp.tools

import io.modelcontextprotocol.kotlin.sdk.types.*
import io.modelcontextprotocol.kotlin.sdk.server.RegisteredTool
import kotlinx.serialization.json.*
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApis
import maestro.cli.engine.EngineApiException
import maestro.cli.engine.FlowEnv
import maestro.cli.engine.FlowPlan
import maestro.cli.engine.FlowRun
import maestro.cli.util.WorkingDirectory
import java.io.File

object RunTool {

    private const val TOOL_NAME = "run"
    private const val TOOL_DESCRIPTION = """
        Simulate user interactions with a mobile device by running raw Maestro commands or Maestro flow files.

        Exactly one of `yaml`, `files`, or `dir` must be provided:

        1) Inline YAML (preferred for exploration/debugging):
           { "device_id": "...", "yaml": "- tapOn: 123" }

        2) Specific test files:
           { "device_id": "...", "files": ["flow1.yaml", "flow2.yaml"] }

        3) Directory with optional tag filtering:
           { "device_id": "...", "dir": "tests/", "include_tags": ["smoke"], "exclude_tags": ["slow"] }

        `env` is optional in all modes and injects environment variables available to the flow.

        Syntax is validated as part of this call; no separate pre-check is needed.

        Some commands require arguments and fail to parse when written bare. `assertScreenshot`
        needs a name (e.g. `assertScreenshot: home_screen` or `assertScreenshot: { path: home_screen }`);
        never emit `- assertScreenshot` on its own. When in doubt, check `cheat_sheet`.

        If no device is running, ask the user to start one first.
        Use `inspect_screen` to get the current screen before guessing at commands.
        Use `cheat_sheet` for Maestro flow syntax.
    """

    /** What the tool says besides, where Maestro 3 is installed and `version` is among its arguments. */
    private const val MAESTRO_3_DESCRIPTION = """
        Maestro 3: flows in `files` or `dir` are run by Maestro 3 when their workspace's `config.yaml` says
        `version: 3`, and by Maestro 2 otherwise. Inline `yaml` is run by Maestro 2 unless `version` is 3.
        Maestro 3 flows are written differently: use `inspect_screen3` and `cheat_sheet3` for them.
    """

    internal fun create(engines: EngineApis): RegisteredTool {
        val maestro3 = engines.maestro3 != null
        return RegisteredTool(
            Tool(
                name = TOOL_NAME,
                description = TOOL_DESCRIPTION.trimIndent() + if (maestro3) "\n\n" + MAESTRO_3_DESCRIPTION.trimIndent() else "",
                inputSchema = buildInputSchema(maestro3),
            )
        ) { request ->
            handle(request, engines)
        }
    }

    /**
     * Runs what the agent named, one flow at a time, which is how an engine runs flows. Which flows a folder
     * holds, and in what order they run, is the engine's to say. Running them in that order, and saying what
     * came of it, is this tool's.
     *
     * Files and folders are run by the engine for the version of Maestro they are written for. Inline YAML
     * belongs to no workspace: Maestro 2 runs it unless the call asks for Maestro 3.
     */
    internal fun handle(
        request: CallToolRequest,
        engines: EngineApis,
    ): CallToolResult {
        val args = when (val parsed = RunToolArgs.parse(request.arguments)) {
            is ParseResult.Failure -> return errorResult(parsed.message)
            is ParseResult.Success -> parsed.args
        }

        return try {
            when (val input = args.input) {
                is RunInput.InlineYaml -> {
                    val engine = if (args.version == 3) engines.maestro3("`version: 3` asks for Maestro 3") else engines.maestro2
                    runInline(engine, args, input.yaml)
                }
                is RunInput.Files -> {
                    // Paths are relative to this server's working directory, which the engine knows nothing of.
                    val files = input.paths.map { WorkingDirectory.resolve(it) }
                    val missing = files.filter { !it.exists() }
                    if (missing.isNotEmpty()) {
                        return errorResult("Files not found: ${missing.joinToString(", ") { it.absolutePath }}")
                    }
                    runFlows(engines.forFlows(files), args, listOf(FlowGroup(files.map { it.absoluteFile }, stopOnFailure = false)))
                }
                is RunInput.Directory -> {
                    val dir = WorkingDirectory.resolve(input.path)
                    val engine = engines.forFlows(listOf(dir))
                    val plan = FlowPlan.ask(
                        engine,
                        FlowPlan.Request(
                            flows = listOf(dir),
                            includeTags = input.includeTags,
                            excludeTags = input.excludeTags,
                        ),
                    )
                    runFlows(engine, args, plan.groups.map { group -> FlowGroup(group.flows.map { it.path.toFile() }, group.stopOnFailure) })
                }
            }
        } catch (e: Exception) {
            failureResult("Failed to run flow", e)
        }
    }

    private class FlowGroup(val flows: List<File>, val stopOnFailure: Boolean)

    private fun runInline(engine: EngineApi, args: RunToolArgs, yaml: String): CallToolResult {
        val env = FlowEnv.withShell(args.env)
        val (run, commands) = run(engine, FlowRun.Request(device = args.deviceId, yaml = yaml, env = env))
        if (!run.passed) return errorResult("Failed to run flow: ${run.error?.message}")

        return CallToolResult(content = listOf(TextContent(buildJsonObject {
            put("success", true)
            put("device_id", args.deviceId)
            put("commands_executed", commands)
            put("message", "Flow executed successfully")
            if (env.isNotEmpty()) putJsonObject("env_vars") { env.forEach { (name, value) -> put(name, value) } }
        }.toString())))
    }

    private fun runFlows(engine: EngineApi, args: RunToolArgs, groups: List<FlowGroup>): CallToolResult {
        class Ran(val file: File, val run: FlowRun, val commands: Int)

        val env = FlowEnv.withShell(args.env)
        val ran = mutableListOf<Ran>()
        for (group in groups) {
            for (flow in group.flows) {
                val (run, commands) = run(engine, FlowRun.Request(device = args.deviceId, flow = flow, env = env))
                ran += Ran(flow, run, commands)
                // The flows of a group that come after one that failed are left out, when the group says so.
                if (!run.passed && group.stopOnFailure) break
            }
        }

        val allPassed = ran.all { it.run.passed }
        val output = buildJsonObject {
            put("success", allPassed)
            put("device_id", args.deviceId)
            put("total_flows", ran.size)
            put("total_commands_executed", ran.filter { it.run.passed }.sumOf { it.commands })
            putJsonArray("results") {
                ran.forEach { flow ->
                    addJsonObject {
                        put("file", flow.file.absolutePath)
                        put("success", flow.run.passed)
                        if (flow.run.passed) {
                            put("commands_executed", flow.commands)
                            put("message", "Flow executed successfully")
                        } else {
                            put("error", flow.run.error?.message ?: "Unknown error")
                            put("message", "Flow execution failed")
                        }
                    }
                }
            }
            if (env.isNotEmpty()) putJsonObject("env_vars") { env.forEach { (name, value) -> put(name, value) } }
            put("message", if (allPassed) "All flows executed successfully" else "Some flows failed to execute")
        }
        return CallToolResult(content = listOf(TextContent(output.toString())), isError = !allPassed)
    }

    /** Runs one flow, and counts the commands it holds, which is what the tool reports of a flow that passed. */
    private fun run(engine: EngineApi, request: FlowRun.Request): Pair<FlowRun, Int> {
        var commands = 0
        val run = try {
            FlowRun.run(engine, request, object : FlowRun.Listener {
                override fun onFlow(flow: FlowRun.Flow) {
                    commands = flow.commands.size
                }
            })
        } catch (e: EngineApiException) {
            // The engine says why no flow could be run, such as a device it cannot connect to.
            throw EngineApiException("Failed to run flow: ${e.message}")
        }
        return run to commands
    }

    private fun buildInputSchema(maestro3: Boolean): ToolSchema = ToolSchema(
        properties = buildJsonObject {
            putJsonObject("device_id") {
                put("type", "string")
                put("description", "The ID of the device to run the flow on. Use `list_devices` to see connected devices.")
            }
            putJsonObject("yaml") {
                put("type", "string")
                put("description", "Inline Maestro flow YAML. Mutually exclusive with `files` and `dir`.")
            }
            putJsonObject("files") {
                put("type", "array")
                put("description", "List of YAML flow files to execute. Mutually exclusive with `yaml` and `dir`.")
                putJsonObject("items") { put("type", "string") }
            }
            putJsonObject("dir") {
                put("type", "string")
                put("description", "Directory containing YAML flow files. Mutually exclusive with `yaml` and `files`.")
            }
            putJsonObject("include_tags") {
                put("type", "array")
                put("description", "Only run flows with at least one of these tags. Valid only with `dir`.")
                putJsonObject("items") { put("type", "string") }
            }
            putJsonObject("exclude_tags") {
                put("type", "array")
                put("description", "Skip flows with any of these tags. Valid only with `dir`.")
                putJsonObject("items") { put("type", "string") }
            }
            putJsonObject("env") {
                put("type", "object")
                put("description", "Environment variables to inject into the flow(s).")
                putJsonObject("additionalProperties") { put("type", "string") }
            }
            if (maestro3) {
                putJsonObject("version") {
                    put("type", "integer")
                    putJsonArray("enum") { add(2); add(3) }
                    put("description", "The version of Maestro inline `yaml` is written for: 2 (the default) or 3, as `version` in a workspace's `config.yaml` says it for files. Valid only with `yaml`: `files` and `dir` are run by the version their workspace declares.")
                }
            }
        },
        required = listOf("device_id"),
    )
}

internal sealed interface RunInput {
    data class InlineYaml(val yaml: String) : RunInput
    data class Files(val paths: List<File>) : RunInput
    data class Directory(
        val path: File,
        val includeTags: List<String>,
        val excludeTags: List<String>,
    ) : RunInput
}

internal data class RunToolArgs(
    val deviceId: String,
    val input: RunInput,
    val env: Map<String, String>,
    /** The version of Maestro inline YAML is written for: 2 or 3. */
    val version: Int = 2,
) {
    companion object {
        fun parse(arguments: JsonObject?): ParseResult {
            if (arguments == null) return ParseResult.Failure("device_id is required")

            val deviceId = arguments["device_id"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: return ParseResult.Failure("device_id is required")

            val yaml = arguments["yaml"]?.jsonPrimitive?.contentOrNull
            val files = arguments["files"]?.jsonArray?.map { it.jsonPrimitive.content }
            val dir = arguments["dir"]?.jsonPrimitive?.contentOrNull
            val includeTags = arguments["include_tags"]?.jsonArray?.map { it.jsonPrimitive.content }
                ?: emptyList()
            val excludeTags = arguments["exclude_tags"]?.jsonArray?.map { it.jsonPrimitive.content }
                ?: emptyList()

            val modesProvided = listOfNotNull(
                yaml?.let { "yaml" },
                files?.let { "files" },
                dir?.let { "dir" },
            )
            when (modesProvided.size) {
                0 -> return ParseResult.Failure(
                    "Exactly one of `yaml`, `files`, or `dir` must be provided"
                )
                1 -> Unit
                else -> return ParseResult.Failure(
                    "`yaml`, `files`, and `dir` are mutually exclusive; got: ${modesProvided.joinToString(", ")}"
                )
            }

            val input: RunInput = when {
                yaml != null -> {
                    if (includeTags.isNotEmpty() || excludeTags.isNotEmpty()) {
                        return ParseResult.Failure("`include_tags` / `exclude_tags` are only valid with `dir`")
                    }
                    RunInput.InlineYaml(yaml)
                }
                files != null -> {
                    if (files.isEmpty()) {
                        return ParseResult.Failure("`files` must contain at least one path")
                    }
                    if (includeTags.isNotEmpty() || excludeTags.isNotEmpty()) {
                        return ParseResult.Failure("`include_tags` / `exclude_tags` are only valid with `dir`")
                    }
                    RunInput.Files(files.map { File(it) })
                }
                dir != null -> RunInput.Directory(File(dir), includeTags, excludeTags)
                else -> error("unreachable")
            }

            val env = arguments["env"]?.jsonObject
                ?.mapValues { it.value.jsonPrimitive.content }
                ?: emptyMap()

            // A number, or the same written as a string.
            val version = when (val asked = (arguments["version"] as? JsonPrimitive)?.contentOrNull) {
                null -> 2
                "2", "3" -> asked.toInt()
                else -> return ParseResult.Failure("`version` must be 2 or 3")
            }
            if ("version" in arguments && input !is RunInput.InlineYaml) {
                return ParseResult.Failure(
                    "`version` is only valid with `yaml`: `files` and `dir` are run by the version of Maestro their workspace's `config.yaml` declares"
                )
            }

            return ParseResult.Success(RunToolArgs(deviceId, input, env, version))
        }
    }
}

internal sealed interface ParseResult {
    data class Success(val args: RunToolArgs) : ParseResult
    data class Failure(val message: String) : ParseResult
}
