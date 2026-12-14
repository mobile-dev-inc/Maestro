package maestro.cli.command

import maestro.cli.analytics.Analytics
import maestro.cli.analytics.UserLoggedOutEvent
import maestro.cli.auth.ApiKey
import maestro.cli.util.PrintUtils.message
import picocli.CommandLine
import java.util.concurrent.Callable

@CommandLine.Command(
    name = "logout",
    description = [
        "Log out of Maestro Cloud"
    ]
)
internal class LogoutCommand : Callable<Int> {

    @CommandLine.Mixin
    var disableANSIMixin: DisableAnsiMixin? = null

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    override fun call(): Int {
        // Track logout event before deleting the token
        Analytics.trackEvent(UserLoggedOutEvent())

        ApiKey.removeToken()

        message("Logged out.")

        return 0
    }

}
