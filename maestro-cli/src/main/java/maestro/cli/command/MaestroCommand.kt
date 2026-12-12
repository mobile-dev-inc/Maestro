package maestro.cli.command

import maestro.cli.engine.Engine
import maestro.cli.mcp.claimMcpStdout
import picocli.CommandLine

/**
 * The `maestro` command as far as the client reads it: the options that may come before a command, and the
 * commands the client runs itself.
 *
 * The options are the engine's, which declares them too (`App` in maestro-2) and gives them their meaning for
 * its own commands. They are repeated here because the client cannot tell which argument is the command
 * without knowing which options take a value. None of them changes what `mcp` does.
 */
@CommandLine.Command(name = "maestro")
private class MaestroCommand {
    @CommandLine.Option(names = ["-h", "--help"], usageHelp = true)
    var help = false

    @CommandLine.Option(names = ["-v", "--version"], versionHelp = true)
    var version = false

    @CommandLine.Option(names = ["--no-color", "--no-ansi"], negatable = true)
    var ansi = true

    @CommandLine.Option(names = ["-p", "--platform"])
    var platform: String? = null

    @CommandLine.Option(names = ["--host"])
    var host: String? = null

    @CommandLine.Option(names = ["--port"])
    var port: Int? = null

    @CommandLine.Option(names = ["--driver-host-port"])
    var driverHostPort: Int? = null

    @CommandLine.Option(names = ["--device", "--udid"])
    var deviceId: String? = null

    @CommandLine.Option(names = ["--verbose"])
    var verbose = false
}

/**
 * Runs the invocation if it is for a command of the client's own, and returns its exit code.
 *
 * Returns null when it is for the engine, which then gets it as it was typed. That is the case when the
 * command is not the client's, and also when what comes before the command is for the engine to answer:
 * `--help`, `--version`, or an option that does not parse.
 */
internal fun runClientCommand(engine: Engine, args: Array<String>): Int? {
    // Every other command starts as fast as it did: there is nothing to parse when no argument names one of
    // the client's.
    if ("mcp" !in args) return null

    val commandLine = CommandLine(MaestroCommand())
        // The first argument that is neither an option nor a command of the client's is a command of the
        // engine's, and everything after it is that command's to read. Set before the commands are added, so
        // that it holds here and not for them: an argument they do not know is an error.
        .setStopAtUnmatched(true)
        .addSubcommand(McpCommand(engine, args.toList()))
        .setUsageHelpWidth(160)
        .setExecutionExceptionHandler { ex, cmd, _ ->
            System.err.println()
            cmd.colorScheme = CommandLine.Help.ColorScheme.Builder()
                .errors(CommandLine.Help.Ansi.Style.fg_red)
                .build()

            cmd.err.println(
                cmd.colorScheme.errorText(ex.message.orEmpty())
            )
            cmd.err.println("\nThe stack trace was:")
            cmd.err.println(ex.stackTraceToString())

            1
        }

    val parsed = try {
        commandLine.parseArgs(*args)
    } catch (e: CommandLine.ParameterException) {
        // What does not parse is reported by whoever owns the command it was given to.
        return if (e.commandLine === commandLine) null else commandLine.parameterExceptionHandler.handleParseException(e, args)
    }
    if (!parsed.hasSubcommand() || parsed.isUsageHelpRequested || parsed.isVersionHelpRequested) return null

    // The MCP server's stdout is the protocol's, and has to be claimed before anything gets to print on it.
    claimMcpStdout()
    return commandLine.execute(*args)
}
