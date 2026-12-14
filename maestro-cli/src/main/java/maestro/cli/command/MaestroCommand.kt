package maestro.cli.command

import maestro.cli.CliError
import maestro.cli.analytics.Analytics
import maestro.cli.analytics.CliCommandRunEvent
import maestro.cli.analytics.CommandArgsSanitizer
import maestro.cli.analytics.RunReport
import maestro.cli.engine.Engine
import maestro.cli.engine.EngineOnly
import maestro.cli.engine.Engines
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
 * The command line is defined here, in the client, whichever engine does the work on devices: what the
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
 * A command that says which engine it uses. The others that use one use Maestro 2.
 *
 * A command that takes flows uses the engine those flows are written for: see [Engines.forFlows]. A command
 * named for Maestro 3, such as `hierarchy3`, uses Maestro 3.
 */
internal interface ChoosesEngine {
    /** Throws [CliError] when no engine can be chosen, or the one that is needed is not installed. */
    fun engine(): Engine
}

/**
 * `maestro` with every command it has, in the order its help lists them.
 *
 * [engines] is for the commands that ask an engine, through its API, for what only an engine knows or does:
 * `mcp` and `hierarchy` for what is on a device, `cloud` for what it uploads, `check-syntax` for what is wrong
 * with a flow, `list-devices` for the devices there are, `test` and `record` for each flow they run.
 */
internal fun maestroCommandLine(engines: Engines): CommandLine {
    val commandLine = CommandLine(MaestroCommand())
        .addSubcommand(TestCommand(engines))
        .addSubcommand(CloudCommand(engines))
        .addSubcommand(RecordCommand(engines))
        .addSubcommand(PrintHierarchyCommand(engines.maestro2))
        .addSubcommand(Hierarchy3Command(engines))
        .addSubcommand(QueryCommand(engines.maestro2))
        .addSubcommand(DownloadSamplesCommand())
        .addSubcommand(LoginCommand())
        .addSubcommand(LogoutCommand())
        .addSubcommand(BugReportCommand())
        .addSubcommand(StudioCommand())
        .addSubcommand(StartDeviceCommand(engines.maestro2))
        .addSubcommand(ListDevicesCommand(engines.maestro2))
        .addSubcommand(ListCloudDevicesCommand())
        .addSubcommand(GenerateCompletion())
        .addSubcommand(ChatCommand())
        .addSubcommand(CheckSyntaxCommand(engines))
        .addSubcommand(McpCommand(engines))
        // Set once the commands are there, so that it holds for them too.
        .setUsageHelpWidth(160)
        .setCaseInsensitiveEnumValuesAllowed(true)
    commandLine.subcommands.getValue("generate-completion").commandSpec.usageMessage().hidden(true)
    // A command for Maestro 3 is listed only where Maestro 3 is installed.
    commandLine.subcommands.getValue("hierarchy3").commandSpec.usageMessage().hidden(engines.maestro3 == null)
    return commandLine
}

/**
 * Runs one invocation of `maestro` and returns its exit code.
 *
 * The client runs every command: help and the version, a command line that does not parse, the completion
 * script, the commands that need no engine, such as `login`, and the commands that ask an engine for their
 * work on devices and flows through its API, such as `test`, `mcp` and `cloud`.
 *
 * Whatever the command, the client reports the run to analytics, and tells the user when a newer Maestro is out.
 */
internal fun runMaestro(engines: Engines, args: Array<String>): Int {
    val commandLine = maestroCommandLine(engines)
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
        // What the engine does not have is turned down before the engine is started. A command that cannot say
        // which engine it uses, because its flows are wrong or the engine is missing, says so itself when it runs.
        val engine = runCatching { (asked as? ChoosesEngine)?.engine() }.getOrNull() ?: engines.maestro2
        val unsupported = EngineSupport.unsupported(parsed, engine)
        when {
            answered != null -> answered.also { versionAsked = commandLine.isVersionHelpRequested }
            unsupported != null -> usageError(command, unsupported)
            // A command, or no command at all, which is a usage error.
            else -> {
                // What a command prints is coloured where the user wants it. An MCP server's stdout is not for colours.
                if (asked is Callable<*> && asked !is McpCommand) AnsiOutput.enable(DisableAnsiMixin.asked(parsed))
                val run = { CommandLine.RunLast().execute(parsed) }
                RunReport.of(asked)?.around(run) ?: run()
            }
        }
    }

    val reportUsageError = commandLine.parameterExceptionHandler
    commandLine.setParameterExceptionHandler { ex, exArgs ->
        report(ex.commandLine)
        val unsupported = EngineSupport.unsupportedCommand(ex.commandLine, engines.maestro2)
        if (unsupported != null) usageError(ex.commandLine, unsupported) else reportUsageError.handleParseException(ex, exArgs)
    }

    commandLine.setExecutionExceptionHandler { ex, cmd, _ ->
        // An empty line on stdout before an error, as there always was, unless stdout is an MCP server's.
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
