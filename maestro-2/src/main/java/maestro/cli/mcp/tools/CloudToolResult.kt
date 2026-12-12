package maestro.cli.mcp.tools

/**
 * What a Maestro Cloud tool of the MCP server answers: the text for the agent, and whether it reports a failure.
 *
 * The MCP server is the maestro client's, and so are the tools' names, descriptions and inputs. What each tool
 * does is still here, with the rest of the cloud code, and the client reaches it through the engine API's
 * `cloud_tool` until the cloud commands move to the client.
 */
internal data class CloudToolResult(val text: String, val isError: Boolean = false)
