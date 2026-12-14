package maestro.cli.command

import net.harawata.appdirs.AppDirsFactory
import picocli.CommandLine
import java.io.File
import java.util.concurrent.Callable

@CommandLine.Command(
    name = "bugreport",
    description = [
        "Report a bug - Help us improve your experience!"
    ]
)
internal class BugReportCommand : Callable<Int> {

    @CommandLine.Mixin
    var disableANSIMixin: DisableAnsiMixin? = null

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    override fun call(): Int {
        val message = """
            Please open an issue on GitHub: https://github.com/mobile-dev-inc/Maestro/issues/new?template=bug_report.yaml
            Attach the files found in this folder ${logDirectory()}
            """.trimIndent()
        println(message)
        return 0
    }

    /** Where an engine keeps the logs of its runs. */
    private fun logDirectory() = File(AppDirsFactory.getInstance().getUserLogDir("maestro", null, "mobile_dev"))

}
