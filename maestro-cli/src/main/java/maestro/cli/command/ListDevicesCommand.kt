package maestro.cli.command

import picocli.CommandLine

@CommandLine.Command(
    name = "list-devices",
    description = ["List local devices available, grouped by platform"],
)
internal class ListDevicesCommand : EngineCommand {

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    @CommandLine.Option(
        names = ["--platform"],
        description = ["Filter by platform: android, ios, web"],
    )
    var platform: String? = null
}
