package maestro.cli.mcp.tools

import io.modelcontextprotocol.kotlin.sdk.types.*
import io.modelcontextprotocol.kotlin.sdk.server.RegisteredTool
import kotlinx.serialization.json.*
import maestro.cli.engine.EngineApi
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

    internal fun create(engine: EngineApi): RegisteredTool {
        return RegisteredTool(
            Tool(
                name = TOOL_NAME,
                description = TOOL_DESCRIPTION.trimIndent(),
                inputSchema = buildInputSchema(),
            )
        ) { request ->
            handle(request, engine)
        }
    }

    internal fun handle(
        request: CallToolRequest,
        engine: EngineApi,
    ): CallToolResult {
        val args = when (val parsed = RunToolArgs.parse(request.arguments)) {
            is ParseResult.Failure -> return errorResult(parsed.message)
            is ParseResult.Success -> parsed.args
        }

        return try {
            // What happened is the engine's to tell, flow by flow, and is passed on as it tells it.
            val result = engine.call("run", engineRequest(args))

            CallToolResult(
                content = listOf(TextContent(result.getValue("output").toString())),
                isError = !result.getValue("success").jsonPrimitive.boolean,
            )
        } catch (e: Exception) {
            failureResult("Failed to run flow", e)
        }
    }

    /**
     * What the engine is asked to run. Paths are made absolute here: they are relative to this server's
     * working directory, which the engine knows nothing of.
     */
    internal fun engineRequest(args: RunToolArgs): JsonObject = buildJsonObject {
        put("device", args.deviceId)
        when (val input = args.input) {
            is RunInput.InlineYaml -> put("yaml", input.yaml)
            is RunInput.Files -> putJsonArray("files") {
                input.paths.forEach { add(WorkingDirectory.resolve(it).absolutePath) }
            }
            is RunInput.Directory -> {
                put("dir", WorkingDirectory.resolve(input.path).absolutePath)
                putJsonArray("include_tags") { input.includeTags.forEach { add(it) } }
                putJsonArray("exclude_tags") { input.excludeTags.forEach { add(it) } }
            }
        }
        putJsonObject("env") { args.env.forEach { (key, value) -> put(key, value) } }
    }

    private fun buildInputSchema(): ToolSchema = ToolSchema(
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

            return ParseResult.Success(RunToolArgs(deviceId, input, env))
        }
    }
}

internal sealed interface ParseResult {
    data class Success(val args: RunToolArgs) : ParseResult
    data class Failure(val message: String) : ParseResult
}
