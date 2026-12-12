/*
 *
 *  Copyright (c) 2022 mobile.dev inc.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 *
 */

package maestro.cli

import maestro.MaestroException
import maestro.cli.analytics.Analytics
import maestro.cli.analytics.CommandArgsSanitizer
import maestro.cli.command.BugReportCommand
import maestro.cli.command.ChatCommand
import maestro.cli.command.CheckSyntaxCommand
import maestro.cli.command.CloudCommand
import maestro.cli.command.DownloadSamplesCommand
import maestro.cli.command.DriverCommand
import maestro.cli.command.ListCloudDevicesCommand
import maestro.cli.command.ListDevicesCommand
import maestro.cli.command.LoginCommand
import maestro.cli.command.LogoutCommand
import maestro.cli.command.PrintHierarchyCommand
import maestro.cli.command.QueryCommand
import maestro.cli.command.RecordCommand
import maestro.cli.command.StartDeviceCommand
import maestro.cli.command.StudioCommand
import maestro.cli.command.TestCommand
import maestro.cli.insights.TestAnalysisManager
import maestro.debuglog.DebugLogStore
import maestro.debuglog.LogConfig
import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Option
import java.util.*
import kotlin.system.exitProcess

/**
 * The commands this engine runs, and the options that may come before one.
 *
 * The maestro client defines the command line and hands a command here as it was typed, so each command is
 * declared here a second time, to read its arguments. `CommandDefinitionsTest` holds these declarations to
 * the client's. The client answers `--help` and `--version` itself, and has commands of its own that are
 * not here, `mcp` among them. It also reports each run to analytics, and checks for a newer Maestro.
 */
@Command(
    name = "maestro",
    subcommands = [
        TestCommand::class,
        CloudCommand::class,
        RecordCommand::class,
        PrintHierarchyCommand::class,
        QueryCommand::class,
        DownloadSamplesCommand::class,
        LoginCommand::class,
        LogoutCommand::class,
        BugReportCommand::class,
        StudioCommand::class,
        StartDeviceCommand::class,
        ListDevicesCommand::class,
        ListCloudDevicesCommand::class,
        ChatCommand::class,
        CheckSyntaxCommand::class,
        DriverCommand::class,
    ]
)
class App {
    @CommandLine.Mixin
    var disableANSIMixin: DisableAnsiMixin? = null

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    @Option(names = ["-v", "--version"], versionHelp = true, description = ["Display CLI version"])
    var requestedVersion: Boolean? = false

    @Option(names = ["-p", "--platform"], description = ["(Optional) Select a platform to run on"])
    var platform: String? = null

    @Option(names = ["--host"], hidden = true)
    var host: String? = null

    @Option(names = ["--port"], hidden = true)
    var port: Int? = null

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

/** [App] as [main] parses it. */
internal fun appCommandLine(): CommandLine =
    CommandLine(App())
        .setUsageHelpWidth(160)
        .setCaseInsensitiveEnumValuesAllowed(true)

private fun printVersion() {
    val props = App::class.java.classLoader.getResourceAsStream("version.properties").use {
        Properties().apply { load(it) }
    }

    println(props["version"])
}

fun main(args: Array<String>) {
    // Establish a consistent logging baseline for every command before any init
    // logging fires. Without this, commands that don't call TestDebugReporter.install()
    // fall back to log4j's default console-at-ERROR config and silently ignore the
    // global --verbose flag. Console-only here (no file) so lightweight commands don't
    // litter the state dir; commands that want a maestro.log still opt in via install().
    LogConfig.configure(logFileName = null, printToConsole = args.contains("--verbose"))

    // Capture a sanitized representation of the invocation as a super-property on every
    // PostHog event this engine still sends. Must run before any analytics event can fire.
    Analytics.commandString = CommandArgsSanitizer.sanitize(args)

    // Disable icon in Mac dock
    // https://stackoverflow.com/a/17544259
    try {
        System.setProperty("apple.awt.UIElement", "true")

        Dependencies.install()

        val commandLine = appCommandLine()
            .setExecutionStrategy(DisableAnsiMixin::executionStrategy)
            .setExecutionExceptionHandler { ex, cmd, cmdParseResult ->

                // make errors red
                println()
                cmd.colorScheme = CommandLine.Help.ColorScheme.Builder()
                    .errors(CommandLine.Help.Ansi.Style.fg_red)
                    .build()

                cmd.err.println(
                    cmd.colorScheme.errorText(ex.message.orEmpty())
                )

                if (
                    ex !is CliError && ex !is MaestroException.UnsupportedJavaVersion
                    && ex !is MaestroException.MissingAppleTeamId && ex !is MaestroException.IOSDeviceDriverSetupException
                ) {
                    cmd.err.println("\nThe stack trace was:")
                    cmd.err.println(ex.stackTraceToString())
                }

                1
            }

        val exitCode = commandLine
            .execute(*args)

        DebugLogStore.finalizeRun()
        TestAnalysisManager.maybeNotify()

        if (commandLine.isVersionHelpRequested) {
            printVersion()
            Analytics.close()
            exitProcess(0)
        }

        Analytics.close()
        exitProcess(exitCode)
    } catch (e: Throwable) {
        Analytics.close()
        throw e
    }
}
