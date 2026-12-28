package maestro.cli.mcp

import com.google.common.truth.Truth.assertThat
import io.mockk.mockk
import io.modelcontextprotocol.kotlin.sdk.server.ClientConnection
import io.modelcontextprotocol.kotlin.sdk.server.RegisteredTool
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.runBlocking
import maestro.cli.analytics.McpFirstToolCallEvent
import maestro.cli.analytics.PostHogEvent
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class FirstToolCallTrackingTest {

    private fun tool(name: String, failFirst: Boolean = false): RegisteredTool {
        var calls = 0
        return RegisteredTool(Tool(name = name, inputSchema = ToolSchema())) {
            if (failFirst && calls++ == 0) error("boom")
            CallToolResult(content = listOf(TextContent("result $name")))
        }
    }

    private fun call(tool: RegisteredTool): CallToolResult = runBlocking {
        tool.handler(mockk<ClientConnection>(), CallToolRequest(CallToolRequestParams(name = tool.tool.name)))
    }

    @Test
    fun `tracks only the first call`() {
        val events = mutableListOf<PostHogEvent>()
        val (a, b) = listOf(tool("A", failFirst = true), tool("B")).withFirstCallTracking { events.add(it) }

        assertThrows<IllegalStateException> { call(a) }
        assertThat((call(a).content.single() as TextContent).text).isEqualTo("result A")
        assertThat((call(b).content.single() as TextContent).text).isEqualTo("result B")

        assertThat(events.filterIsInstance<McpFirstToolCallEvent>().map { it.tool_name }).containsExactly("A")
    }
}
