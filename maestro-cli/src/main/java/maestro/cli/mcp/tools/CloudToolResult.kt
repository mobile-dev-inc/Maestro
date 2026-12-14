package maestro.cli.mcp.tools

/** What a Maestro Cloud tool of the MCP server answers: the text for the agent, and whether it reports a failure. */
internal data class CloudToolResult(val text: String, val isError: Boolean = false)
