package maestro.cli.engineapi

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import maestro.cli.Dependencies
import maestro.cli.DisableAnsiMixin
import maestro.cli.analytics.Analytics
import maestro.cli.analytics.CliCommandRunEvent
import maestro.cli.analytics.CommandArgsSanitizer
import maestro.cli.insights.TestAnalysisManager
import maestro.cli.mcp.McpMaestroSessionManager
import maestro.cli.mcp.viewer.McpViewerEvents
import maestro.cli.printUpdateNotice
import maestro.cli.update.Updates
import maestro.debuglog.DebugLogStore
import maestro.debuglog.LogConfig
import org.jline.jansi.Ansi
import kotlin.system.exitProcess

/**
 * The engine API: what the maestro client asks of an engine to serve a command of its own, such as the MCP
 * server, where handing the whole invocation to the engine would not do.
 *
 * The client starts this as a process, named by `api-main-class` in `engine.properties`, and talks to it
 * over stdin and stdout, one JSON object a line:
 *
 *     -> {"id": 1, "method": "hierarchy", "params": {"device": "emulator-5554"}}
 *     <- {"id": 1, "result": {"hierarchy": "..."}}
 *
 *     -> {"id": 2, "method": "screenshot", "params": {"device": "nope"}}
 *     <- {"id": 2, "error": {"message": "Failed to take screenshot: CliError: Device with id nope is not connected"}}
 *
 *     <- {"event": "viewer", "data": {"type": "driver.tap", ...}}
 *
 * Requests are answered as they finish, in any order. An error's message is written for the person or agent
 * who made the request and is shown to them as it is. A device is connected to by the first request that
 * names it, and stays connected until stdin closes, which is also how the client ends the process.
 *
 * | Method       | Params                                                                 | Result                                                              |
 * |--------------|------------------------------------------------------------------------|---------------------------------------------------------------------|
 * | `devices`    |                                                                        | `devices`: each with `device_id`, `name`, `platform`, `type`, `connected` |
 * | `hierarchy`  | `device`                                                               | `hierarchy`: the screen's view hierarchy, as text for an agent      |
 * | `screenshot` | `device`                                                               | `png`: the screen, base64                                           |
 * | `run`        | `device`, `env`, and `yaml`, `files` or `dir` (`include_tags`, `exclude_tags`) | `success`, and `output`: what happened, flow by flow          |
 *
 * `viewer` events say what a run is doing as it does it: the commands of the flow and their state, and the
 * taps, swipes and text sent to the device.
 *
 * `cloud_tool` is not part of the API an engine has to offer. It runs the MCP server's Maestro Cloud tools,
 * which still live here, and goes when they move to the client with the cloud commands.
 *
 * [args] say what the client is running: the name of its command, then the command line as it was typed. They
 * are only reported to analytics, as the command that ran.
 *
 * A run the client serves starts and ends as one this engine runs does (`main` in `App.kt`): it is reported
 * to analytics, and the user is told when a newer Maestro is out. The client relies on that for what it
 * answers without asking anything, such as `--help`: it starts this, and closes stdin.
 */
fun main(args: Array<String>) {
    // stdout carries the API and nothing else. Whatever prints from here on, this process's own notices or
    // a library's banner, goes to stderr, which the client leaves on the terminal.
    val channel = System.out
    System.setOut(System.err)

    LogConfig.configure(logFileName = null, printToConsole = false)
    // What this process prints for a person goes to stderr, in colour only when that is a terminal.
    Ansi.setEnabled(DisableAnsiMixin.isTerminal(2))
    val clientCommand = args.firstOrNull()
    Analytics.commandString = CommandArgsSanitizer.sanitize(args.drop(1).toTypedArray())

    try {
        // Keeps the JVM out of the macOS dock, as for every other command.
        System.setProperty("apple.awt.UIElement", "true")
        Analytics.warnAndEnableAnalyticsIfNotDisable()
        clientCommand?.let { command ->
            runCatching { Analytics.trackEvent(CliCommandRunEvent(command = command)) }
        }
        Dependencies.install()
        Updates.fetchUpdatesAsync()

        val sessions = McpMaestroSessionManager()
        val server = EngineApiServer(System.`in`, channel, engineApiMethods(sessions))
        val json = jacksonObjectMapper()
        val viewerEvents = McpViewerEvents.register { event -> server.emit("viewer", json.writeValueAsString(event)) }
        try {
            server.serve()
        } finally {
            viewerEvents.close()
            sessions.close()
        }
        DebugLogStore.finalizeRun()
        TestAnalysisManager.maybeNotify()
        printUpdateNotice()
    } finally {
        Analytics.close()
    }
    exitProcess(0)
}
