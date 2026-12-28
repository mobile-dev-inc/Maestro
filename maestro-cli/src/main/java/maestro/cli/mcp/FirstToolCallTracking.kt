package maestro.cli.mcp

import io.modelcontextprotocol.kotlin.sdk.server.RegisteredTool
import maestro.cli.analytics.Analytics
import maestro.cli.analytics.McpFirstToolCallEvent
import maestro.cli.analytics.PostHogEvent
import java.util.concurrent.atomic.AtomicBoolean

internal fun List<RegisteredTool>.withFirstCallTracking(
    track: (PostHogEvent) -> Unit = Analytics::trackEvent,
): List<RegisteredTool> {
    val fired = AtomicBoolean(false)
    return map { tool ->
        val original = tool.handler
        RegisteredTool(tool.tool) { request ->
            if (fired.compareAndSet(false, true)) {
                runCatching { track(McpFirstToolCallEvent(tool_name = tool.tool.name)) }
            }
            original(request)
        }
    }
}
