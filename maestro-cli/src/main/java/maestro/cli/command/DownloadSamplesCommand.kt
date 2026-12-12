package maestro.cli.command

import picocli.CommandLine
import picocli.CommandLine.Option
import java.io.File

@CommandLine.Command(
    name = "download-samples",
    description = [
        "Download sample apps and flows for trying out maestro without setting up your own app"
    ]
)
internal class DownloadSamplesCommand : EngineCommand {

    @CommandLine.Mixin
    var disableANSIMixin: DisableAnsiMixin? = null

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    @Option(names = ["-o", "--output"], description = ["Output directory"])
    var outputDirectory: File? = null
}
