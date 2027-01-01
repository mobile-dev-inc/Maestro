package maestro.cli.mcp.tools

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import maestro.Maestro
import maestro.cli.PretendingFlowExecutor
import maestro.cli.mcp.viewer.CommandStatus
import maestro.cli.mcp.viewer.McpViewerEvents
import maestro.cli.mcp.viewer.ViewerEvent
import maestro.cli.report.TestDebugReporter
import maestro.cli.util.WorkingDirectory
import maestro.flowrunner.SequentialFlowSuiteRunner
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.exists

/**
 * Calls the `run` tool in each of its three modes, with an executor that reads real flow files and only
 * pretends to execute them, and no device.
 */
class RunToolRunTest {

    @TempDir
    lateinit var temp: Path

    private lateinit var workspace: Path
    private lateinit var debugOutput: Path
    private lateinit var originalBaseDir: File

    private val executor = PretendingFlowExecutor()
    private val devicesAskedFor = mutableListOf<String>()

    @BeforeEach
    fun setUp() {
        workspace = Files.createDirectories(temp.resolve("workspace"))
        debugOutput = temp.resolve("debug")
        originalBaseDir = WorkingDirectory.baseDir
        WorkingDirectory.baseDir = workspace.toFile()
        mockkObject(TestDebugReporter)
        every { TestDebugReporter.getDebugOutputPath() } returns debugOutput
    }

    @AfterEach
    fun tearDown() {
        WorkingDirectory.baseDir = originalBaseDir
        unmockkObject(TestDebugReporter)
    }

    private fun flow(path: String, name: String? = null, tags: List<String> = emptyList(), commands: String = "- launchApp\n- tapOn: Continue\n"): Path {
        val config = buildString {
            append("appId: com.example\n")
            name?.let { append("name: $it\n") }
            if (tags.isNotEmpty()) append("tags:\n" + tags.joinToString("") { "  - $it\n" })
        }
        return file(path, "$config---\n$commands")
    }

    private fun file(path: String, content: String): Path {
        val file = workspace.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, content)
    }

    private fun run(arguments: JsonObjectBuilder.() -> Unit): CallToolResult = runBlocking { call(arguments) }

    private suspend fun call(arguments: JsonObjectBuilder.() -> Unit): CallToolResult = RunTool.handle(
        CallToolRequest(
            CallToolRequestParams(
                name = "run",
                arguments = buildJsonObject {
                    put("device_id", "emulator-5554")
                    arguments()
                },
            ),
        ),
        executor,
        SequentialFlowSuiteRunner(),
    ) { deviceId ->
        devicesAskedFor += deviceId
        mockk<Maestro>(relaxed = true)
    }

    private fun CallToolResult.text() = (content.single() as TextContent).text

    private fun CallToolResult.json(): JsonObject = Json.parseToJsonElement(text()).jsonObject

    private fun executedFlows() = executor.executed.map { it.first.path.fileName.toString() }

    @Test
    fun `inline YAML is executed as a flow in the working directory, and no file is written for it`() {
        // When
        val result = run {
            put("yaml", "appId: com.example\n---\n- launchApp\n- tapOn: Continue\n- back\n")
            putJsonObject("env") { put("USERNAME", "someone") }
        }

        // Then
        assertThat(result.isError).isFalse()
        val json = result.json()
        assertThat(json.keys).containsExactly("success", "device_id", "commands_executed", "message", "env_vars").inOrder()
        assertThat(json["success"]!!.jsonPrimitive.content).isEqualTo("true")
        assertThat(json["device_id"]!!.jsonPrimitive.content).isEqualTo("emulator-5554")
        assertThat(json["commands_executed"]!!.jsonPrimitive.content).isEqualTo("3")
        assertThat(json["message"]!!.jsonPrimitive.content).isEqualTo("Flow executed successfully")
        assertThat(json["env_vars"]!!.jsonObject["USERNAME"]!!.jsonPrimitive.content).isEqualTo("someone")
        assertThat(json["env_vars"]!!.jsonObject.keys).doesNotContain("MAESTRO_DEVICE_UDID")

        val (flowFile, options) = executor.executed.single()
        assertThat(flowFile.text).contains("- tapOn: Continue")
        assertThat(flowFile.path.parent).isEqualTo(workspace)
        assertThat(flowFile.workspaceRoot).isEqualTo(workspace)
        assertThat(flowFile.path.exists()).isFalse()
        assertThat(Files.list(workspace).use { it.toList() }).isEmpty()
        assertThat(options.env).containsAtLeast("USERNAME", "someone", "MAESTRO_DEVICE_UDID", "emulator-5554")
        assertThat(options.outputDir.parent).isEqualTo(debugOutput)
        assertThat(options.outputDir.exists()).isTrue()
        assertThat(devicesAskedFor).containsExactly("emulator-5554")
    }

    @Test
    fun `inline YAML can run a flow file beside the working directory's own`() {
        // Given
        flow("shared/login.yaml")

        // When
        val result = run { put("yaml", "appId: com.example\n---\n- runFlow: shared/login.yaml\n") }

        // Then
        assertThat(result.isError).isFalse()
        assertThat(result.json()["commands_executed"]!!.jsonPrimitive.content).isEqualTo("1")
    }

    @Test
    fun `inline YAML that fails answers with why`() {
        // Given
        executor.failing = setOf("maestro-flow")

        // When
        val result = run { put("yaml", "appId: com.example\n---\n- launchApp\n") }

        // Then
        assertThat(result.isError).isTrue()
        assertThat(result.text()).isEqualTo("Failed to run flow: Assertion is false: maestro-flow works")
    }

    @Test
    fun `inline YAML that does not load answers with what is wrong, and nothing is executed`() {
        // When
        val result = run { put("yaml", "appId: com.example\n---\n- notACommand: x\n") }

        // Then
        assertThat(result.isError).isTrue()
        assertThat(result.text())
            .startsWith("Failed to run flow: ${workspace.resolve("maestro-flow.yaml")}:3:14: Invalid Command: notACommand")
        assertThat(executor.executed).isEmpty()
    }

    @Test
    fun `files are executed in the order given, each with its own result and output folder`() {
        // Given
        flow("login.yaml", name = "Log in")
        flow("checkout.yaml", commands = "- launchApp\n- tapOn: Buy\n- back\n")

        // When
        val result = run {
            putJsonArray("files") {
                add("login.yaml")
                add("checkout.yaml")
            }
        }

        // Then
        assertThat(result.isError).isFalse()
        val withoutEnv = JsonObject(result.json() - "env_vars")
        assertThat(withoutEnv.toString()).isEqualTo(
            """{"success":true,"device_id":"emulator-5554","total_flows":2,"total_commands_executed":5,"results":[""" +
                """{"file":"${workspace.resolve("login.yaml")}","success":true,"commands_executed":2,"message":"Flow executed successfully"},""" +
                """{"file":"${workspace.resolve("checkout.yaml")}","success":true,"commands_executed":3,"message":"Flow executed successfully"}],""" +
                """"message":"All flows executed successfully"}""",
        )
        assertThat(executor.executed.map { it.second.outputDir })
            .containsExactly(debugOutput.resolve("Log in"), debugOutput.resolve("checkout")).inOrder()
        assertThat(executor.executed.map { it.first.workspaceRoot }.distinct()).containsExactly(workspace)
    }

    @Test
    fun `a file that fails is reported with why, the files after it still run, and its commands are not counted`() {
        // Given
        flow("login.yaml")
        flow("checkout.yaml")
        executor.failing = setOf("login")

        // When
        val result = run {
            putJsonArray("files") {
                add("login.yaml")
                add("checkout.yaml")
            }
        }

        // Then
        assertThat(result.isError).isTrue()
        val withoutEnv = JsonObject(result.json() - "env_vars")
        assertThat(withoutEnv.toString()).isEqualTo(
            """{"success":false,"device_id":"emulator-5554","total_flows":2,"total_commands_executed":2,"results":[""" +
                """{"file":"${workspace.resolve("login.yaml")}","success":false,"error":"Assertion is false: login works","message":"Flow execution failed"},""" +
                """{"file":"${workspace.resolve("checkout.yaml")}","success":true,"commands_executed":2,"message":"Flow executed successfully"}],""" +
                """"message":"Some flows failed to execute"}""",
        )
    }

    @Test
    fun `files are not chosen or ordered by the folder's config`() {
        // Given
        file("config.yaml", "includeTags:\n  - never\nexecutionOrder:\n  flowsOrder:\n    - checkout\n")
        flow("login.yaml")
        flow("checkout.yaml")

        // When
        val result = run {
            putJsonArray("files") {
                add("login.yaml")
                add("checkout.yaml")
            }
        }

        // Then
        assertThat(result.isError).isFalse()
        assertThat(executedFlows()).containsExactly("login.yaml", "checkout.yaml").inOrder()
    }

    @Test
    fun `a file named twice runs twice, with a result and an output folder each time`() {
        // Given
        flow("login.yaml")

        // When
        val result = run {
            putJsonArray("files") {
                add("login.yaml")
                add("login.yaml")
            }
        }

        // Then
        assertThat(result.isError).isFalse()
        assertThat(executedFlows()).containsExactly("login.yaml", "login.yaml")
        val json = result.json()
        assertThat(json["total_flows"]!!.jsonPrimitive.content).isEqualTo("2")
        assertThat(json["total_commands_executed"]!!.jsonPrimitive.content).isEqualTo("4")
        assertThat(json["results"]!!.jsonArray.map { it.jsonObject["file"]!!.jsonPrimitive.content })
            .containsExactly(workspace.resolve("login.yaml").toString(), workspace.resolve("login.yaml").toString())
        assertThat(executor.executed.map { it.second.outputDir })
            .containsExactly(debugOutput.resolve("login"), debugOutput.resolve("login-2")).inOrder()
    }

    @Test
    fun `a named file runs whatever it is called, also when a folder search would leave it out`() {
        // Given: a flow that is not named like a YAML file, and one named like a workspace config.
        flow("steps.txt")
        flow("config.yaml")
        flow("login.yaml")

        // When
        val result = run {
            putJsonArray("files") {
                add("steps.txt")
                add("config.yaml")
                add("login.yaml")
            }
        }

        // Then
        assertThat(result.isError).isFalse()
        assertThat(executedFlows()).containsExactly("steps.txt", "config.yaml", "login.yaml").inOrder()
        assertThat(result.json()["total_flows"]!!.jsonPrimitive.content).isEqualTo("3")
    }

    @Test
    fun `a folder named among the files is not searched, and is an error that names it`() {
        // Given
        flow("login.yaml")
        flow("more/checkout.yaml")

        // When
        val result = run {
            putJsonArray("files") {
                add("login.yaml")
                add("more")
            }
        }

        // Then
        assertThat(result.isError).isTrue()
        assertThat(result.text()).startsWith("1 flow does not load:\nmore:")
        assertThat(executor.executed).isEmpty()
    }

    @Test
    fun `a file that is missing is named, and nothing is executed`() {
        // Given
        flow("login.yaml")

        // When
        val result = run {
            putJsonArray("files") {
                add("login.yaml")
                add("nothere.yaml")
            }
        }

        // Then
        assertThat(result.isError).isTrue()
        assertThat(result.text()).isEqualTo("Files not found: ${workspace.resolve("nothere.yaml")}")
        assertThat(executor.executed).isEmpty()
        assertThat(devicesAskedFor).isEmpty()
    }

    @Test
    fun `files that do not load are all named, and nothing is executed`() {
        // Given
        flow("login.yaml")
        flow("broken.yaml", commands = "- notACommand\n")
        flow("also_broken.yaml", commands = "- tapOn:\n    nonsense: true\n")

        // When
        val result = run {
            putJsonArray("files") {
                add("login.yaml")
                add("broken.yaml")
                add("also_broken.yaml")
            }
        }

        // Then
        assertThat(result.isError).isTrue()
        assertThat(result.text()).startsWith("2 flows do not load:")
        assertThat(result.text()).contains("broken.yaml")
        assertThat(result.text()).contains("also_broken.yaml")
        assertThat(executor.executed).isEmpty()
        assertThat(devicesAskedFor).isEmpty()
    }

    @Test
    fun `a folder's flows are chosen by its config and the tags given, and ordered by its config`() {
        // Given
        file("flows/config.yaml", "excludeTags:\n  - wip\nexecutionOrder:\n  flowsOrder:\n    - second\n    - first\n")
        flow("flows/a.yaml", name = "first", tags = listOf("smoke"))
        flow("flows/b.yaml", name = "second", tags = listOf("smoke"))
        flow("flows/c.yaml", name = "third", tags = listOf("smoke", "wip"))
        flow("flows/d.yaml", name = "fourth", tags = listOf("slow"))
        flow("flows/e.yaml", name = "fifth", tags = listOf("smoke"))

        // When
        val result = run {
            put("dir", "flows")
            putJsonArray("include_tags") { add("smoke") }
        }

        // Then
        assertThat(result.isError).isFalse()
        assertThat(executedFlows()).containsExactly("b.yaml", "a.yaml", "e.yaml").inOrder()
        assertThat(executor.executed.map { it.first.workspaceRoot }.distinct()).containsExactly(workspace.resolve("flows"))
        val json = result.json()
        assertThat(json["total_flows"]!!.jsonPrimitive.content).isEqualTo("3")
        assertThat(json["results"]!!.jsonArray.map { it.jsonObject["file"]!!.jsonPrimitive.content }).containsExactly(
            workspace.resolve("flows/b.yaml").toString(),
            workspace.resolve("flows/a.yaml").toString(),
            workspace.resolve("flows/e.yaml").toString(),
        ).inOrder()
    }

    @Test
    fun `an ordered flow that is not run after a failure has no result`() {
        // Given
        file("config.yaml", "executionOrder:\n  continueOnFailure: false\n  flowsOrder:\n    - first\n    - second\n")
        flow("a.yaml", name = "first")
        flow("b.yaml", name = "second")
        flow("c.yaml", name = "unordered")
        executor.failing = setOf("first")

        // When
        val result = run { put("dir", ".") }

        // Then
        assertThat(result.isError).isTrue()
        assertThat(executedFlows()).containsExactly("a.yaml", "c.yaml").inOrder()
        val json = result.json()
        assertThat(json["total_flows"]!!.jsonPrimitive.content).isEqualTo("2")
        assertThat(json["total_commands_executed"]!!.jsonPrimitive.content).isEqualTo("2")
        assertThat(json["results"]!!.jsonArray.map { it.jsonObject["success"]!!.jsonPrimitive.content })
            .containsExactly("false", "true").inOrder()
    }

    @Test
    fun `a folder with no flow for the tags given answers with an error, and nothing is executed`() {
        // Given
        flow("login.yaml", tags = listOf("smoke"))

        // When
        val result = run {
            put("dir", ".")
            putJsonArray("include_tags") { add("nope") }
        }

        // Then
        assertThat(result.isError).isTrue()
        assertThat(result.text()).startsWith("Include / Exclude tags did not match any Flows:")
        assertThat(executor.executed).isEmpty()
    }

    @Test
    fun `the viewer is shown each flow's commands as they run`() {
        // Given
        flow("login.yaml")
        val shown = mutableListOf<ViewerEvent>()
        val registration = McpViewerEvents.register { shown += it }

        // When
        registration.use { run { putJsonArray("files") { add("login.yaml") } } }

        // Then
        val states = shown.filterIsInstance<ViewerEvent.FlowState>()
        assertThat(states.first().commands.map { it.yaml }).containsExactly("launchApp", "tapOn: Continue").inOrder()
        assertThat(states.first().commands.map { it.status }.distinct()).containsExactly(CommandStatus.PENDING)
        assertThat(states.last().commands.map { it.status }.distinct()).containsExactly(CommandStatus.COMPLETED)
    }

    @Test
    fun `two calls at once are executed one after the other`() {
        // Given
        flow("login.yaml")
        val executing = AtomicInteger()
        val mostAtOnce = AtomicInteger()
        executor.whileExecuting = {
            mostAtOnce.accumulateAndGet(executing.incrementAndGet(), ::maxOf)
            delay(100)
            executing.decrementAndGet()
        }

        // When
        runBlocking(Dispatchers.Default) {
            (1..3).map { async { call { putJsonArray("files") { add("login.yaml") } } } }.awaitAll()
        }

        // Then
        assertThat(executor.executed).hasSize(3)
        assertThat(mostAtOnce.get()).isEqualTo(1)
    }

    @Test
    fun `a call that is cancelled while it waits for its turn stops waiting, and never executes`() {
        // Given: a first call that is executing until it is let go.
        flow("login.yaml")
        flow("checkout.yaml")
        val firstIsExecuting = CompletableDeferred<Unit>()
        val letFirstFinish = CompletableDeferred<Unit>()
        executor.whileExecuting = {
            firstIsExecuting.complete(Unit)
            letFirstFinish.await()
        }

        runBlocking(Dispatchers.Default) {
            val first = async { call { putJsonArray("files") { add("login.yaml") } } }
            firstIsExecuting.await()
            val second = async { call { putJsonArray("files") { add("checkout.yaml") } } }
            delay(200)

            // When
            second.cancelAndJoin()

            // Then
            assertThat(second.isCancelled).isTrue()
            letFirstFinish.complete(Unit)
            assertThat(first.await().isError).isFalse()
        }
        assertThat(executedFlows()).containsExactly("login.yaml")
    }
}
