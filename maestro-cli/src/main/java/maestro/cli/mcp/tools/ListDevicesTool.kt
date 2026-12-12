package maestro.cli.mcp.tools

import io.modelcontextprotocol.kotlin.sdk.types.*
import io.modelcontextprotocol.kotlin.sdk.server.RegisteredTool
import kotlinx.serialization.json.*
import maestro.cli.engine.EngineApi

object ListDevicesTool {
    internal fun create(engine: EngineApi): RegisteredTool {
        return RegisteredTool(
            Tool(
                name = "list_devices",
                description = "List all available devices that can be launched for automation.",
                inputSchema = ToolSchema(
                    properties = buildJsonObject { },
                    required = emptyList()
                )
            )
        ) { _ ->
            try {
                // The engine's answer is the tool's: the devices that are up, then those that can be started.
                CallToolResult(content = listOf(TextContent(engine.call("devices").toString())))
            } catch (e: Exception) {
                failureResult("Failed to list devices", e)
            }
        }
    }
}
