package maestro.cli.command

import maestro.cli.CliError
import picocli.CommandLine
import java.util.concurrent.Callable

/**
 * `maestro mcp` as the engine's command list shows it. The MCP server itself runs in the maestro client, which
 * never passes that invocation on. This is reached only when the engine is started on its own, or when `mcp`
 * comes after an option that the client does not know.
 */
@CommandLine.Command(
    name = "mcp",
    description = [
        "Starts the Maestro MCP server, exposing Maestro device and automation commands as Model Context Protocol (MCP) tools over STDIO for LLM agents and automation clients."
    ],
)
class McpCommand : Callable<Int> {

    @CommandLine.Unmatched
    private var options: MutableList<String> = mutableListOf()

    override fun call(): Int {
        throw CliError(
            "The MCP server cannot be started this way. Run it as: maestro mcp [--no-viewer] [--viewer-port=<viewerPort>] [--working-dir=<workingDir>]"
        )
    }
}
