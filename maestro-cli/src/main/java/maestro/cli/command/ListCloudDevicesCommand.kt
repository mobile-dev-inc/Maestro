package maestro.cli.command

import picocli.CommandLine

@CommandLine.Command(
    name = "list-cloud-devices",
    description = ["List devices available on Maestro Cloud, grouped by platform"],
)
internal class ListCloudDevicesCommand : EngineCommand {

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    @CommandLine.Option(
        names = ["--platform"],
        description = ["Filter by platform: android, ios, web"],
    )
    var platform: String? = null
}
