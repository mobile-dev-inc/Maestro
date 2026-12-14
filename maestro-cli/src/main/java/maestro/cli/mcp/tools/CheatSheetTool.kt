package maestro.cli.mcp.tools

import io.modelcontextprotocol.kotlin.sdk.types.*
import io.modelcontextprotocol.kotlin.sdk.server.RegisteredTool
import kotlinx.serialization.json.*
import maestro.cli.engine.EngineApis
import maestro.utils.HttpClient
import okhttp3.Request
import kotlin.time.Duration.Companion.minutes

object CheatSheetTool {

    /**
     * The syntax of Maestro 3 flows, which the Maestro 3 engine has itself: its `syntax`. It is passed on as
     * it is, so it always matches the engine that runs the flows.
     */
    internal fun createForMaestro3(engines: EngineApis): RegisteredTool = RegisteredTool(
        Tool(
            name = "cheat_sheet3",
            description = "Get the Maestro 3 flow syntax: how flow files, selectors and conditions work, then every command " +
                "and its arguments. It comes from the installed Maestro 3 itself, so it matches what `run` accepts. " +
                "Use it in place of `cheat_sheet` for Maestro 3 flows (flows of a workspace whose `config.yaml` says " +
                "`version: 3`), and call it before writing a command you haven't used yet in this session. " +
                "Where it says `inspect_screen`, use `inspect_screen3`.",
            inputSchema = ToolSchema(properties = buildJsonObject {}, required = emptyList()),
        )
    ) { _ ->
        try {
            val answer = engines.maestro3("`cheat_sheet3` is the syntax of Maestro 3").call("syntax")
            CallToolResult(content = listOf(TextContent(answer.getValue("syntax").jsonPrimitive.content)))
        } catch (e: Exception) {
            errorResult("Failed to get cheat sheet: ${e.message}")
        }
    }

    fun create(): RegisteredTool {
        return RegisteredTool(
            Tool(
                name = "cheat_sheet",
                description = "Get the Maestro cheat sheet with common commands and syntax examples. " +
                    "Returns comprehensive documentation on Maestro flow syntax, commands, and best practices.",
                inputSchema = ToolSchema(
                    properties = buildJsonObject {},
                    required = emptyList()
                )
            )
        ) { _ ->
            try {
                val client = HttpClient.build(
                    name = "CheatSheetTool",
                    readTimeout = 2.minutes
                )

                val httpRequest = Request.Builder()
                    .url("https://api.copilot.mobile.dev/v2/bot/maestro-cheat-sheet")
                    .get()
                    .build()
                
                val response = client.newCall(httpRequest).execute()
                
                response.use {
                    if (!response.isSuccessful) {
                        val errorMessage = response.body?.string().takeIf { it?.isNotEmpty() == true } ?: "Unknown error"
                        return@RegisteredTool CallToolResult(
                            content = listOf(TextContent("Failed to get cheat sheet (${response.code}): $errorMessage")),
                            isError = true
                        )
                    }
                    
                    val cheatSheetContent = response.body?.string() ?: ""
                    
                    CallToolResult(content = listOf(TextContent(cheatSheetContent)))
                }
            } catch (e: Exception) {
                CallToolResult(
                    content = listOf(TextContent("Failed to get cheat sheet: ${e.message}")),
                    isError = true
                )
            }
        }
    }
}