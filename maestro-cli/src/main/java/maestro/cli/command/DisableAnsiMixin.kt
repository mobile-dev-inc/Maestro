package maestro.cli.command

import picocli.CommandLine

internal class DisableAnsiMixin {
    @CommandLine.Option(
        names = ["--no-color", "--no-ansi"],
        negatable = true,
        description = ["Enable / disable colors and ansi output"]
    )
    var enableANSIOutput = true

    companion object {

        /**
         * What the command line said about colours: true for `--ansi`, false for `--no-ansi`, wherever on it,
         * and null when it said neither or did not parse.
         */
        fun asked(parseResult: CommandLine.ParseResult?): Boolean? {
            val parserWithANSIOption = findFirstParserWithMatchedParamLabel(parseResult ?: return null, "<enableANSIOutput>")
            val mixin = parserWithANSIOption?.commandSpec()?.mixins()?.values?.firstNotNullOfOrNull { it.userObject() as? DisableAnsiMixin }
            return mixin?.enableANSIOutput
        }

        private fun findFirstParserWithMatchedParamLabel(parseResult: CommandLine.ParseResult, paramLabel: String): CommandLine.ParseResult? {
            val found = parseResult.matchedOptions().find { it.paramLabel() == paramLabel }
            if (found != null) {
                return parseResult
            }

            parseResult.subcommands().forEach {
                return findFirstParserWithMatchedParamLabel(it, paramLabel) ?: return@forEach
            }

            return null
        }
    }
}
