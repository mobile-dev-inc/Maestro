package maestro.cli.command

import picocli.CommandLine

internal class ShowHelpMixin {
    @CommandLine.Option(
        names = ["-h", "--help"],
        usageHelp = true,
        description = ["Display help message"],
    )
    var help = false
}
