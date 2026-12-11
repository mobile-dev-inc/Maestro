package maestro.cli.mcp.tools

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import maestro.cli.mcp.McpMaestroSessionManager
import maestro.orchestra.MaestroCommand
import maestro.orchestra.Orchestra
import maestro.orchestra.workspace.WorkspaceExecutionPlanner.ExecutionPlan
import maestro.orchestra.workspace.WorkspaceExecutionPlanner.FlowSequence
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import uk.org.webcompere.systemstubs.environment.EnvironmentVariables
import uk.org.webcompere.systemstubs.jupiter.SystemStub
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension
import java.nio.file.Files
import java.nio.file.Path

@ExtendWith(SystemStubsExtension::class)
class RunToolTest {

    @SystemStub
    private val environmentVariables = EnvironmentVariables()

    @Test
    fun `parse accepts inline yaml mode`() {
        val args = expectParseSuccess(
            buildArgs {
                put("device_id", "device-1")
                put("yaml", "- tapOn: Search")
            }
        )

        assertThat(args.deviceId).isEqualTo("device-1")
        assertThat(args.input).isInstanceOf(RunInput.InlineYaml::class.java)
        assertThat((args.input as RunInput.InlineYaml).yaml).isEqualTo("- tapOn: Search")
        assertThat(args.env).isEmpty()
    }

    @Test
    fun `parse accepts files mode`() {
        val args = expectParseSuccess(
            buildArgs {
                put("device_id", "device-1")
                putJsonArray("files") {
                    add("flow1.yaml")
                    add("flow2.yaml")
                }
            }
        )

        val files = args.input as RunInput.Files
        assertThat(files.paths.map { it.path }).containsExactly("flow1.yaml", "flow2.yaml").inOrder()
    }

    @Test
    fun `parse accepts dir mode with tags`() {
        val args = expectParseSuccess(
            buildArgs {
                put("device_id", "device-1")
                put("dir", "tests/")
                putJsonArray("include_tags") {
                    add("smoke")
                    add("regression")
                }
                putJsonArray("exclude_tags") { add("slow") }
            }
        )

        val dir = args.input as RunInput.Directory
        assertThat(dir.path.path).isEqualTo("tests")
        assertThat(dir.includeTags).containsExactly("smoke", "regression").inOrder()
        assertThat(dir.excludeTags).containsExactly("slow")
    }

    @Test
    fun `parse rejects missing device_id`() {
        val failure = expectParseFailure(
            buildArgs { put("yaml", "- tapOn: x") }
        )
        assertThat(failure).contains("device_id")
    }

    @Test
    fun `parse rejects no mode provided`() {
        val failure = expectParseFailure(
            buildArgs { put("device_id", "device-1") }
        )
        assertThat(failure).contains("Exactly one of")
    }

    @Test
    fun `parse rejects multiple modes provided`() {
        val failure = expectParseFailure(
            buildArgs {
                put("device_id", "device-1")
                put("yaml", "- tapOn: x")
                putJsonArray("files") { add("a.yaml") }
            }
        )
        assertThat(failure).contains("mutually exclusive")
    }

    @Test
    fun `parse rejects all three modes provided`() {
        val failure = expectParseFailure(
            buildArgs {
                put("device_id", "device-1")
                put("yaml", "- tapOn: x")
                putJsonArray("files") { add("a.yaml") }
                put("dir", "tests/")
            }
        )
        assertThat(failure).contains("mutually exclusive")
    }

    @Test
    fun `parse rejects empty files list`() {
        val failure = expectParseFailure(
            buildArgs {
                put("device_id", "device-1")
                putJsonArray("files") {}
            }
        )
        assertThat(failure).contains("at least one path")
    }

    @Test
    fun `parse rejects tags with inline yaml`() {
        val failure = expectParseFailure(
            buildArgs {
                put("device_id", "device-1")
                put("yaml", "- tapOn: x")
                putJsonArray("include_tags") { add("smoke") }
            }
        )
        assertThat(failure).contains("only valid with `dir`")
    }

    @Test
    fun `parse rejects tags with files mode`() {
        val failure = expectParseFailure(
            buildArgs {
                put("device_id", "device-1")
                putJsonArray("files") { add("a.yaml") }
                putJsonArray("exclude_tags") { add("slow") }
            }
        )
        assertThat(failure).contains("only valid with `dir`")
    }

    @Test
    fun `parse captures env map`() {
        val args = expectParseSuccess(
            buildArgs {
                put("device_id", "device-1")
                put("yaml", "- tapOn: x")
                putJsonObject("env") {
                    put("APP_ID", "com.example.app")
                    put("LANG", "en")
                }
            }
        )

        assertThat(args.env).containsExactly("APP_ID", "com.example.app", "LANG", "en")
    }

    @Test
    fun `handle returns error result when args are invalid`() {
        val result = RunTool.handle(
            CallToolRequest(CallToolRequestParams(name = "run", arguments = buildArgs { put("yaml", "- tapOn: x") })),
            McpMaestroSessionManager(),
        )

        assertThat(result.isError).isTrue()
        val text = (result.content.single() as TextContent).text
        assertThat(text).contains("device_id")
    }

    @Test
    fun `runInline does not echo shell MAESTRO_ env vars or inject MAESTRO_CLOUD_API_KEY`() {
        environmentVariables.set("MAESTRO_CLOUD_API_KEY", "secret-cloud-key")
        environmentVariables.set("MAESTRO_APP_ENV", "staging")

        val capturedCommands = slot<List<MaestroCommand>>()
        val orchestra = mockk<Orchestra>()
        coEvery { orchestra.runFlow(capture(capturedCommands)) } returns mockk(relaxed = true)

        val result = RunTool.runInline(
            deviceId = "device-1",
            orchestra = orchestra,
            yaml = "appId: com.example.app\n---\n- tapOn: Login\n",
            env = mapOf("APP_ID" to "com.example.app"),
        )

        assertThat(result.success).isTrue()
        val returnedEnv = result.payload["env_vars"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertThat(returnedEnv).containsExactly("APP_ID", "com.example.app")

        val injectedEnv = capturedCommands.captured.first().defineVariablesCommand!!.env
        assertThat(injectedEnv["APP_ID"]).isEqualTo("com.example.app")
        assertThat(injectedEnv["MAESTRO_APP_ENV"]).isEqualTo("staging")
        assertThat(injectedEnv).doesNotContainKey("MAESTRO_CLOUD_API_KEY")
    }

    @Test
    fun `runInline omits env_vars when caller passes no env even if shell has MAESTRO_ vars`() {
        environmentVariables.set("MAESTRO_CLOUD_API_KEY", "secret-cloud-key")
        environmentVariables.set("MAESTRO_APP_ENV", "staging")

        val orchestra = mockk<Orchestra>()
        coEvery { orchestra.runFlow(any()) } returns mockk(relaxed = true)

        val result = RunTool.runInline(
            deviceId = "device-1",
            orchestra = orchestra,
            yaml = "appId: com.example.app\n---\n- tapOn: Login\n",
            env = emptyMap(),
        )

        assertThat(result.success).isTrue()
        assertThat(result.payload).doesNotContainKey("env_vars")
    }

    @Test
    fun `runPlan does not echo shell MAESTRO_ env vars or inject MAESTRO_CLOUD_API_KEY`(@TempDir tempDir: Path) {
        environmentVariables.set("MAESTRO_CLOUD_API_KEY", "secret-cloud-key")
        environmentVariables.set("MAESTRO_APP_ENV", "staging")

        val flowFile = tempDir.resolve("flow.yaml")
        Files.writeString(flowFile, "appId: com.example.app\n---\n- tapOn: Login\n")

        val capturedCommands = slot<List<MaestroCommand>>()
        val orchestra = mockk<Orchestra>()
        coEvery { orchestra.runFlow(capture(capturedCommands)) } returns mockk(relaxed = true)

        val plan = ExecutionPlan(
            flowsToRun = listOf(flowFile),
            sequence = FlowSequence(emptyList()),
        )

        val result = RunTool.runPlan(
            deviceId = "device-1",
            orchestra = orchestra,
            plan = plan,
            env = mapOf("APP_ID" to "com.example.app"),
        )

        assertThat(result.success).isTrue()
        val returnedEnv = result.payload["env_vars"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertThat(returnedEnv).containsExactly("APP_ID", "com.example.app")

        val injectedEnv = capturedCommands.captured.first().defineVariablesCommand!!.env
        assertThat(injectedEnv["APP_ID"]).isEqualTo("com.example.app")
        assertThat(injectedEnv["MAESTRO_APP_ENV"]).isEqualTo("staging")
        assertThat(injectedEnv).doesNotContainKey("MAESTRO_CLOUD_API_KEY")
    }

    @Test
    fun `runPlan omits env_vars when caller passes no env even if shell has MAESTRO_ vars`(@TempDir tempDir: Path) {
        environmentVariables.set("MAESTRO_CLOUD_API_KEY", "secret-cloud-key")
        environmentVariables.set("MAESTRO_APP_ENV", "staging")

        val flowFile = tempDir.resolve("flow.yaml")
        Files.writeString(flowFile, "appId: com.example.app\n---\n- tapOn: Login\n")

        val orchestra = mockk<Orchestra>()
        coEvery { orchestra.runFlow(any()) } returns mockk(relaxed = true)

        val plan = ExecutionPlan(
            flowsToRun = listOf(flowFile),
            sequence = FlowSequence(emptyList()),
        )

        val result = RunTool.runPlan(
            deviceId = "device-1",
            orchestra = orchestra,
            plan = plan,
            env = emptyMap(),
        )

        assertThat(result.success).isTrue()
        assertThat(result.payload).doesNotContainKey("env_vars")
    }

    private fun expectParseSuccess(arguments: JsonObject): RunToolArgs {
        val result = RunToolArgs.parse(arguments)
        assertThat(result).isInstanceOf(ParseResult.Success::class.java)
        return (result as ParseResult.Success).args
    }

    private fun expectParseFailure(arguments: JsonObject): String {
        val result = RunToolArgs.parse(arguments)
        assertThat(result).isInstanceOf(ParseResult.Failure::class.java)
        return (result as ParseResult.Failure).message
    }

    private fun buildArgs(builder: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject(builder)
}
