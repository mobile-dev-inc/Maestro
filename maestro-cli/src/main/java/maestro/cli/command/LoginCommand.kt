package maestro.cli.command

import picocli.CommandLine
import picocli.CommandLine.Option

@CommandLine.Command(
    name = "login",
    description = [
        "Log into Maestro Cloud"
    ]
)
internal class LoginCommand : EngineCommand {

    @CommandLine.Mixin
    var disableANSIMixin: DisableAnsiMixin? = null

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    @Option(names = ["--api-url", "--apiUrl"], description = ["API base URL"])
    var apiUrl: String = "https://api.copilot.mobile.dev"
}
