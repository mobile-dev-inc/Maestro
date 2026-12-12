package maestro.cli.command

import picocli.CommandLine

@CommandLine.Command(
    name = "chat",
    description = [
        "Discontinued. Use Maestro MCP instead: https://docs.maestro.dev/get-started/maestro-mcp"
    ],
    hidden = true
)
internal class ChatCommand : EngineCommand {

    @CommandLine.Option(order = 0, names = ["--api-key", "--apiKey"], hidden = true)
    var apiKey: String? = null

    @CommandLine.Option(order = 1, names = ["--api-url", "--apiUrl"], hidden = true)
    var apiUrl: String? = null

    @CommandLine.Option(order = 2, names = ["--ask"], hidden = true)
    var ask: String? = null
}
