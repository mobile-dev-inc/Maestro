package maestro.cli.mcp.tools

import io.modelcontextprotocol.kotlin.sdk.types.*
import io.modelcontextprotocol.kotlin.sdk.server.RegisteredTool
import kotlinx.serialization.json.*
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineDevice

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
                // The engine's devices: the ones that are up, then the ones that can be started.
                val devices = EngineDevice.list(engine)
                val listed = buildJsonObject {
                    putJsonArray("devices") {
                        (devices.filter { it.connected } + devices.filterNot { it.connected }).forEach { device ->
                            addJsonObject {
                                put("device_id", device.id)
                                put("name", device.name)
                                put("platform", device.platform)
                                put("type", device.type)
                                put("connected", device.connected)
                            }
                        }
                    }
                }
                CallToolResult(content = listOf(TextContent(listed.toString())))
            } catch (e: Exception) {
                failureResult("Failed to list devices", e)
            }
        }
    }
}
