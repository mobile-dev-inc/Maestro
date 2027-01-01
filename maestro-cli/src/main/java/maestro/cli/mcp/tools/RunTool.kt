package maestro.cli.mcp.tools

import io.modelcontextprotocol.kotlin.sdk.types.*
import io.modelcontextprotocol.kotlin.sdk.server.RegisteredTool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import maestro.Maestro
import maestro.cli.mcp.McpMaestroSessionManager
import maestro.cli.mcp.viewer.McpViewerFlowListener
import maestro.cli.report.TestDebugReporter
import maestro.cli.util.FlowEnv
import maestro.cli.util.FlowLoadErrors
import maestro.cli.util.WorkingDirectory
import maestro.cli.util.WorkspaceRoot
import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FlowExecutor
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import maestro.flowexecutor.maestro2.Maestro2FlowExecutor
import maestro.flowrunner.FlowSuite
import maestro.flowrunner.FlowSuiteConfig
import maestro.flowrunner.FlowSuiteListener
import maestro.flowrunner.FlowSuiteLoadException
import maestro.flowrunner.FlowSuiteRunner
import maestro.flowrunner.InvalidFlowsException
import maestro.flowrunner.SequentialFlowSuiteRunner
import maestro.flowrunner.Workspace
import maestro.flowrunner.FlowResult as SuiteFlowResult
import maestro.orchestra.error.ValidationError
import maestro.orchestra.yaml.YamlCommandReader
import java.io.File
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText

object RunTool {

    private const val TOOL_NAME = "run"

    // The name inline YAML is given as a flow file. No file of this name is written.
    private const val INLINE_FLOW_FILE_NAME = "maestro-flow.yaml"

    // One executor for the server's whole life. Its executions must not overlap, and a client can send a
    // second call before the first one answers, so a call waits here for the one before it, whichever
    // device each is for. A call that is cancelled while it waits stops waiting.
    private val executor: FlowExecutor<Maestro> by lazy { Maestro2FlowExecutor() }
    private val oneExecutionAtATime = Mutex()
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

        Calls run one at a time. A call made while another is still running waits for it to finish,
        also when the two are for different devices.

        Some commands require arguments and fail to parse when written bare. `assertScreenshot`
        needs a name (e.g. `assertScreenshot: home_screen` or `assertScreenshot: { path: home_screen }`);
        never emit `- assertScreenshot` on its own. When in doubt, check `cheat_sheet`.

        If no device is running, ask the user to start one first.
        Use `inspect_screen` to get the current screen before guessing at commands.
        Use `cheat_sheet` for Maestro flow syntax.
    """

    internal fun create(sessionManager: McpMaestroSessionManager): RegisteredTool {
        return RegisteredTool(
            Tool(
                name = TOOL_NAME,
                description = TOOL_DESCRIPTION.trimIndent(),
                inputSchema = buildInputSchema(),
            )
        ) { request ->
            handle(request, sessionManager)
        }
    }

    /** Runs what the request asks for on the device the session manager has for it. */
    internal suspend fun handle(
        request: CallToolRequest,
        sessionManager: McpMaestroSessionManager,
    ): CallToolResult = handle(request, executor, SequentialFlowSuiteRunner()) { deviceId ->
        sessionManager.withSession(deviceId) { session -> session.maestro }
    }

    /**
     * @param executor reads and executes the flows.
     * @param runner runs the flows of `files` and `dir` one after another.
     * @param deviceFor connects to the device that has the given id, or returns the connection it has.
     */
    internal suspend fun handle(
        request: CallToolRequest,
        executor: FlowExecutor<Maestro>,
        runner: FlowSuiteRunner,
        deviceFor: (deviceId: String) -> Maestro,
    ): CallToolResult {
        val args = when (val parsed = RunToolArgs.parse(request.arguments)) {
            is ParseResult.Failure -> return errorResult(parsed.message)
            is ParseResult.Success -> parsed.args
        }

        // Reading flows shares nothing between calls, so it is done before the call waits for its turn.
        val flows = ReadFlows(executor)
        val executable = try {
            resolveExecutable(args.input, flows)
        } catch (e: FlowInputException) {
            return errorResult(e.message ?: "Invalid input")
        } catch (e: ValidationError) {
            return errorResult(e.message ?: "Invalid workspace")
        }

        return try {
            val result = oneExecutionAtATime.withLock {
                // Connecting to a device and driving it block their thread.
                withContext(Dispatchers.IO) {
                    val run = Run(args.deviceId, deviceFor(args.deviceId), flows, args.env)
                    when (executable) {
                        is Executable.Inline -> runInline(run, executable.flowFile, executable.flow)
                        is Executable.Suite -> runSuite(run, runner, executable.suite)
                    }
                }
            }

            CallToolResult(
                content = listOf(TextContent(result.payload.toString())),
                isError = !result.success,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errorResult("Failed to run flow: ${e.message}")
        }
    }

    private fun resolveExecutable(input: RunInput, flows: ReadFlows): Executable = when (input) {
        is RunInput.InlineYaml -> inlineFlow(input.yaml, flows)
        is RunInput.Files -> Executable.Suite(filesAsNamed(resolveFiles(input.paths), flows))
        is RunInput.Directory -> Executable.Suite(loadDirectory(input.path, input.includeTags, input.excludeTags, flows))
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

    /**
     * Inline YAML is a flow whose text is given and whose file is never written. The file is named in the
     * server's working directory, so what the flow refers to is found from there.
     */
    private fun inlineFlow(yaml: String, flows: ReadFlows): Executable.Inline {
        val path = WorkingDirectory.baseDir.toPath().toAbsolutePath().resolve(INLINE_FLOW_FILE_NAME)
        val flowFile = FlowFile(path = path, workspaceRoot = WorkspaceRoot.of(listOf(path)), text = yaml)
        val flow = try {
            flows.readFlow(flowFile)
        } catch (e: InvalidFlowException) {
            // Each problem with its place, as the errors for `files` and `dir` give them.
            val problems = e.diagnostics.joinToString("\n") {
                "${it.file}:${it.line}${it.column?.let { column -> ":$column" }.orEmpty()}: ${it.message}"
            }.ifEmpty { e.message.orEmpty() }
            throw FlowInputException("Failed to run flow: " + FlowLoadErrors.withRoot(problems, e.diagnostics, flowFile.workspaceRoot))
        }
        return Executable.Inline(flowFile, flow)
    }

    /**
     * The files as they were named: each one is a flow, in the order given, as many times as it was named.
     * No config chooses among them or orders them, and nothing about a file's name or shape leaves it out.
     * They are all read before any runs, so the error for files that do not load names every one of them.
     */
    private fun filesAsNamed(paths: List<Path>, flows: ReadFlows): FlowSuite {
        val root = WorkspaceRoot.of(paths)
        val flowFiles = paths.map { FlowFile(path = it, workspaceRoot = root) }
        val broken = LinkedHashMap<FlowFile, List<Diagnostic>>()
        flowFiles.distinct().forEach { flowFile ->
            try {
                flows.readFlow(flowFile)
            } catch (e: InvalidFlowException) {
                broken[flowFile] = e.diagnostics
            }
        }
        if (broken.isNotEmpty()) throw FlowInputException(FlowLoadErrors.message(InvalidFlowsException(broken), root))
        return FlowSuite(otherFlows = flowFiles)
    }

    private suspend fun runInline(run: Run, flowFile: FlowFile, flow: FlowInfo): RunResult {
        val result = run.flows.execute(flowFile, run.maestro, run.optionsFor(flowFile), listOf(run.viewerListener(inlineFlow = flowFile)))
        if (result.verdict != Verdict.Passed) {
            throw FlowDidNotPass(result.failure?.message ?: "Unknown error")
        }
        return RunResult(
            payload = buildJsonObject {
                put("success", true)
                put("device_id", run.deviceId)
                put("commands_executed", flow.commands.size)
                put("message", "Flow executed successfully")
                if (run.envWithShell.isNotEmpty()) putEnv("env_vars", run.envWithShell)
            },
            success = true,
        )
    }

    private suspend fun runSuite(run: Run, runner: FlowSuiteRunner, suite: FlowSuite): RunResult {
        val listener = run.viewerListener(inlineFlow = null)
        val suiteResult = runner.run(
            suite = suite,
            executor = run.flows,
            device = run.maestro,
            optionsFor = run::optionsFor,
            listeners = listOf(object : FlowSuiteListener, FlowListener by listener {}),
        )
        // An ordered flow that was not run after one before it failed is left out, as it has no result.
        val results = suiteResult.flows.filterIsInstance<SuiteFlowResult.Executed>().map { executed ->
            val file = executed.flowFile.path.toFile().absolutePath
            if (executed.verdict == Verdict.Passed) {
                FlowResult.Success(file, run.flows.info(executed.flowFile)?.commands?.size ?: 0)
            } else {
                FlowResult.Failure(file, executed.failure?.message ?: "Unknown error")
            }
        }

        val allOk = results.all { it is FlowResult.Success }
        val totalCommands = results.filterIsInstance<FlowResult.Success>().sumOf { it.commandCount }

        val payload = buildJsonObject {
            put("success", allOk)
            put("device_id", run.deviceId)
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
            if (run.envWithShell.isNotEmpty()) putEnv("env_vars", run.envWithShell)
            put(
                "message",
                if (allOk) "All flows executed successfully" else "Some flows failed to execute",
            )
        }
        return RunResult(payload = payload, success = allOk)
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

    /** The suite a folder's own config asks for, with the tags of the request added to the config's. */
    private fun loadDirectory(
        dir: File,
        includeTags: List<String>,
        excludeTags: List<String>,
        flows: ReadFlows,
    ): FlowSuite {
        val directory = WorkingDirectory.resolve(dir).toPath().toAbsolutePath()
        val configPath = WorkspaceRoot.configFileIn(listOf(directory))
        // Read first with the reader of the whole config, so a config it rejects is rejected in its words.
        configPath?.let { YamlCommandReader.readWorkspaceConfig(it) }
        val config = (configPath?.let { FlowSuiteConfig.fromFile(it) } ?: FlowSuiteConfig())
            .withCallerTags(includeTags, excludeTags)
        return loadSuite(config, flows, within = listOf(directory))
    }

    private fun loadSuite(config: FlowSuiteConfig, flows: ReadFlows, within: List<Path>): FlowSuite {
        val root = WorkspaceRoot.of(within)
        return try {
            Workspace(root).loadFlowSuite(config, flows, within = within)
        } catch (e: FlowSuiteLoadException) {
            throw FlowInputException(FlowLoadErrors.message(e, root))
        }
    }

    private fun JsonObjectBuilder.putEnv(key: String, env: Map<String, String>) {
        putJsonObject(key) { env.forEach { (k, v) -> put(k, v) } }
    }

    private fun errorResult(message: String): CallToolResult =
        CallToolResult(content = listOf(TextContent(message)), isError = true)

    internal data class RunResult(val payload: JsonObject, val success: Boolean)

    private sealed interface Executable {
        data class Inline(val flowFile: FlowFile, val flow: FlowInfo) : Executable
        data class Suite(val suite: FlowSuite) : Executable
    }

    private sealed interface FlowResult {
        val file: String

        data class Success(override val file: String, val commandCount: Int) : FlowResult
        data class Failure(override val file: String, val error: String) : FlowResult
    }

    /** Reads flows with [executor], each one once however many times it is asked for. */
    private class ReadFlows(private val executor: FlowExecutor<Maestro>) : FlowExecutor<Maestro> by executor {
        private val read = HashMap<FlowFile, FlowInfo>()

        override fun readFlow(flowFile: FlowFile): FlowInfo = read.getOrPut(flowFile) { executor.readFlow(flowFile) }

        /** The flow as the executor reads it, or null when it does not load. */
        fun info(flowFile: FlowFile): FlowInfo? = try {
            readFlow(flowFile)
        } catch (notLoading: InvalidFlowException) {
            null
        }

        /** The flow that was read with the given id, or null when none was. */
        fun info(flowId: String): FlowInfo? = read.entries.firstOrNull { it.key.id == flowId }?.value
    }

    /** What one call runs with: the device, the flows as they were read and the variables they are given. */
    private class Run(
        val deviceId: String,
        val maestro: Maestro,
        val flows: ReadFlows,
        private val env: Map<String, String>,
    ) {
        val envWithShell = FlowEnv.withShell(env)

        // Every flow of one call puts its folder under the same folder, which is made when the first one asks.
        private val outputRoot by lazy { TestDebugReporter.getDebugOutputPath() }

        fun optionsFor(flowFile: FlowFile) = FlowOptions(
            env = FlowEnv.external(env, deviceId),
            // Each execution gets a folder of its own, named after the flow, for what the flow writes.
            outputDir = TestDebugReporter.createFlowDir(
                outputRoot,
                flows.info(flowFile)?.name ?: flowFile.path.nameWithoutExtension,
            ),
        )

        /**
         * @param inlineFlow the flow whose text was given in the call and is in no file, or null when the
         * call runs files.
         */
        fun viewerListener(inlineFlow: FlowFile?): FlowListener = McpViewerFlowListener(
            flowInfo = { flowId -> flows.info(flowId) },
            sourceOf = { path -> inlineFlow?.takeIf { it.path == path }?.text ?: path.readTextOrNull() },
        )
    }

    private fun Path.readTextOrNull(): String? = try {
        readText()
    } catch (unreadable: IOException) {
        null
    }

    private class FlowInputException(message: String) : RuntimeException(message)

    /** An inline flow that did not pass. Its message is what the call answers. */
    private class FlowDidNotPass(message: String) : RuntimeException(message)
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
