package maestro.cli.command

import picocli.CommandLine

@CommandLine.Command(
    name = "check-syntax",
    description = [
        "Check the syntax of Maestro flow files and report every problem found",
        "It does not check the JavaScript inside \${...} or whether a command is supported on a given platform.",
    ],
)
internal class CheckSyntaxCommand : EngineCommand {

    @CommandLine.Parameters(
        arity = "1..*",
        paramLabel = "<file>",
        description = ["Maestro flow files to check, or \"-\" for stdin"],
    )
    lateinit var files: List<String>

    @CommandLine.Option(
        names = ["--format"],
        description = ["Output format: \${COMPLETION-CANDIDATES} (default: \${DEFAULT-VALUE})"],
    )
    var format: Format = Format.TEXT

    enum class Format { TEXT, JSON }
}
