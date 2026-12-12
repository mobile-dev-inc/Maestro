package maestro.cli.command

import maestro.cli.api.ApiClient
import maestro.cli.auth.Auth
import picocli.CommandLine
import picocli.CommandLine.Option
import java.util.concurrent.Callable

@CommandLine.Command(
    name = "login",
    description = [
        "Log into Maestro Cloud"
    ]
)
internal class LoginCommand : Callable<Int> {

    @CommandLine.Mixin
    var disableANSIMixin: DisableAnsiMixin? = null

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    @Option(names = ["--api-url", "--apiUrl"], description = ["API base URL"])
    var apiUrl: String = "https://api.copilot.mobile.dev"

    override fun call(): Int {
        Auth(ApiClient(apiUrl)).triggerSignInFlow()

        return 0
    }

}
