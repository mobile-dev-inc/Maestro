package maestro.cli.command

import maestro.cli.CliError
import maestro.cli.analytics.Analytics
import maestro.cli.analytics.CliCommandRunEvent
import maestro.cli.analytics.CommandArgsSanitizer
import maestro.cli.analytics.RunReport
import maestro.cli.engine.Engine
import maestro.cli.engine.EngineOnly
import maestro.cli.engine.EngineProcess
import maestro.cli.engine.EngineSupport
import maestro.cli.insights.AnalysisNotification
import maestro.cli.update.Updates
import maestro.cli.update.printUpdateNotice
import maestro.cli.util.EnvUtils
import maestro.cli.view.AnsiOutput
import picocli.AutoComplete.GenerateCompletion
import picocli.CommandLine
import picocli.CommandLine.Option
import java.util.concurrent.Callable

/**
 * The `maestro` command: the options that may come before a command. [maestroCommandLine] adds the commands.
 *
 * The command line is defined here, in the client, whichever engine ends up running a command: what the
 * commands are called, which options they take and what their help says.
 */
@CommandLine.Command(name = "maestro")
internal class MaestroCommand {
    @CommandLine.Mixin
    var disableANSIMixin: DisableAnsiMixin? = null

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    @Option(names = ["-v", "--version"], versionHelp = true, description = ["Display CLI version"])
    var requestedVersion: Boolean? = false

    @Option(names = ["-p", "--platform"], description = ["(Optional) Select a platform to run on"])
    var platform: String? = null

    @EngineOnly(Engine.MAESTRO_2)
    @Option(names = ["--host"], hidden = true)
    var host: String? = null

    @EngineOnly(Engine.MAESTRO_2)
    @Option(names = ["--port"], hidden = true)
    var port: Int? = null

    @EngineOnly(Engine.MAESTRO_2)
    @Option(names = ["--driver-host-port"], hidden = true)
    var driverHostPort: Int? = null

    @Option(
        names = ["--device", "--udid"],
        description = ["(Optional) Device ID to run on explicitly, can be a comma separated list of IDs: --device \"Emulator_1,Emulator_2\" "],
    )
    var deviceId: String? = null

    @Option(names = ["--verbose"], description = ["Enable verbose logging"])
    var verbose: Boolean = false
}

/**
 * `maestro` with every command it has, in the order its help lists them.
 *
 * [engine] is for the commands the client runs that ask an engine, through its API, for what only an engine
 * knows: `mcp` for what it does on devices, `cloud` for what it uploads, `check-syntax` for what is wrong with
 * a flow, `list-devices` for the devices there are, `test` for each flow of a suite.
 */
internal fun maestroCommandLine(engine: Engine): CommandLine {
    val commandLine = CommandLine(MaestroCommand())
        .addSubcommand(TestCommand(engine))
        .addSubcommand(CloudCommand(engine))
        .addSubcommand(RecordCommand())
        .addSubcommand(PrintHierarchyCommand(engine))
        .addSubcommand(QueryCommand())
        .addSubcommand(DownloadSamplesCommand())
        .addSubcommand(LoginCommand())
        .addSubcommand(LogoutCommand())
        .addSubcommand(BugReportCommand())
        .addSubcommand(StudioCommand())
        .addSubcommand(StartDeviceCommand())
        .addSubcommand(ListDevicesCommand(engine))
        .addSubcommand(ListCloudDevicesCommand())
        .addSubcommand(GenerateCompletion())
        .addSubcommand(ChatCommand())
        .addSubcommand(CheckSyntaxCommand(engine))
        .addSubcommand(DriverCommand())
        .addSubcommand(McpCommand(engine))
        // Set once the commands are there, so that it holds for them too.
        .setUsageHelpWidth(160)
        .setCaseInsensitiveEnumValuesAllowed(true)
    commandLine.subcommands.getValue("generate-completion").commandSpec.usageMessage().hidden(true)
    return commandLine
}

/**
 * Runs one invocation of `maestro` and returns its exit code.
 *
 * A command that an engine runs goes to the engine as it was typed. So does a command line that names such a
 * command and does not parse: the engine reads its commands' arguments itself, and says what is wrong with
 * them. The client answers the rest: help and the version, a command line that names no command, the
 * completion script, the commands that ask an engine for part of their work through its API, such as `test`,
 * `mcp` and `cloud`, and the commands that need no engine, such as `login`.
 *
 * Whoever answers, the client reports the run to analytics, and tells the user when a newer Maestro is out.
 */
internal fun runMaestro(engine: Engine, args: Array<String>): Int {
    val arguments = args.toList()
    val engineProcess = EngineProcess(engine)
    val commandLine = maestroCommandLine(engine)
    var versionAsked = false
    var reported = false
    // A run is reported once, also when a command gets as far as running before it rejects its arguments.
    fun report(command: CommandLine) {
        if (!reported) reportRun(command)
        reported = true
    }

    Analytics.commandString = CommandArgsSanitizer.sanitize(args)
    Updates.fetchUpdatesAsync()

    commandLine.setExecutionStrategy { parsed ->
        val command = parsed.asCommandLineList().last()
        val asked = command.getCommand<Any>()
        report(command)
        // Prints the help that was asked for, or the completion script, and is null when neither was.
        val answered = CommandLine.executeHelpRequest(parsed)
        // What the engine does not have is turned down before the engine is started.
        val unsupported = EngineSupport.unsupported(parsed, engine)
        when {
            answered != null -> answered.also { versionAsked = commandLine.isVersionHelpRequested }
            unsupported != null -> usageError(command, unsupported)
            asked is EngineCommand -> {
                val run = { engineProcess.run(arguments) }
                RunReport.of(asked)?.around(run) ?: run()
            }
            // A command of the client's own, or no command at all, which is a usage error.
            else -> {
                // What such a command prints is coloured by the engine's rule. An MCP server's stdout is not for colours.
                if (asked is Callable<*> && asked !is McpCommand) AnsiOutput.enable(DisableAnsiMixin.asked(parsed))
                val run = { CommandLine.RunLast().execute(parsed) }
                RunReport.of(asked)?.around(run) ?: run()
            }
        }
    }

    val reportUsageError = commandLine.parameterExceptionHandler
    commandLine.setParameterExceptionHandler { ex, exArgs ->
        report(ex.commandLine)
        val unsupported = EngineSupport.unsupportedCommand(ex.commandLine, engine)
        when {
            unsupported != null -> usageError(ex.commandLine, unsupported)
            ex.commandLine.getCommand<Any>() is EngineCommand -> engineProcess.run(arguments)
            else -> reportUsageError.handleParseException(ex, exArgs)
        }
    }

    commandLine.setExecutionExceptionHandler { ex, cmd, _ ->
        // An empty line on stdout, as the engine has before an error, unless stdout is an MCP server's.
        (if (cmd.getCommand<Any>() is McpCommand) System.err else System.out).println()
        cmd.colorScheme = CommandLine.Help.ColorScheme.Builder()
            .errors(CommandLine.Help.Ansi.Style.fg_red)
            .build()

        cmd.err.println(
            cmd.colorScheme.errorText(ex.message.orEmpty())
        )
        if (ex !is CliError) {
            cmd.err.println("\nThe stack trace was:")
            cmd.err.println(ex.stackTraceToString())
        }

        1
    }

    try {
        val exitCode = commandLine.execute(*args)
        val ansi = DisableAnsiMixin.asked(commandLine.parseResult)
        AnalysisNotification.maybeNotify(ansi)
        printUpdateNotice(ansi)
        // After the help, when both were asked for, and after the notice. picocli prints no version where none
        // is declared.
        if (versionAsked) println(EnvUtils.versionString())
        return exitCode
    } finally {
        Analytics.close()
    }
}

/** Says what is wrong with the command line, where the usage of [command] would not help, and returns the exit code. */
private fun usageError(command: CommandLine, message: String): Int {
    command.err.println(command.colorScheme.errorText(message))
    return CommandLine.ExitCode.USAGE
}

/**
 * What a run starts with, whatever it goes on to do: the notice a first run gets about analytics, and the
 * event that says which command ran. A command line that does not parse is reported too, under the command
 * it got as far as.
 */
private fun reportRun(command: CommandLine) {
    // An MCP server's stdout is the protocol's, from its first byte.
    val notice = if (command.getCommand<Any>() is McpCommand) System.err else System.out
    // Analytics must never stop the command from running.
    runCatching {
        Analytics.warnAndEnableAnalyticsIfNotDisable(notice)
        Analytics.trackEvent(CliCommandRunEvent(command = commandRunName(command)))
    }
}

/**
 * The name a run is reported under: the command [commandLine] belongs to, e.g. "test", or "maestro" when no
 * command was given, as in `maestro --help`.
 */
internal fun commandRunName(commandLine: CommandLine): String {
    var command = commandLine
    while (command.parent?.parent != null) command = command.parent
    return command.commandName
}
