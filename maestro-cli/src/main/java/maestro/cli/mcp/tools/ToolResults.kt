package maestro.cli.mcp.tools

import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import maestro.cli.engine.EngineApiException

internal fun errorResult(message: String): CallToolResult =
    CallToolResult(content = listOf(TextContent(message)), isError = true)

/**
 * The result of a tool call that failed with [e]. An engine words its own failures, and the agent reads them
 * as they are. Anything else went wrong on this side of the engine, and is introduced by [what] was being done.
 */
internal fun failureResult(what: String, e: Exception): CallToolResult =
    errorResult(if (e is EngineApiException) e.message.orEmpty() else "$what: ${e.message}")
