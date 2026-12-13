package maestro.cli.engineapi

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import maestro.cli.Dependencies
import maestro.cli.DisableAnsiMixin
import maestro.cli.mcp.McpMaestroSessionManager
import maestro.cli.mcp.viewer.McpViewerEvents
import maestro.debuglog.DebugLogStore
import maestro.debuglog.LogConfig
import org.jline.jansi.Ansi
import kotlin.system.exitProcess

/**
 * The engine API: what the maestro client asks of an engine to serve a command of its own, such as the MCP
 * server or `cloud`, where handing the whole invocation to the engine would not do.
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
 * `plan` says which flows a selection holds and in what order they run, without running them, and what it
 * takes to run them somewhere else. The client goes by it to send flows to Maestro Cloud, which is the
 * client's to talk to (see `PlanMethod.kt`):
 *
 * | Method | Params                                                                              | Result                                                              |
 * |--------|-------------------------------------------------------------------------------------|---------------------------------------------------------------------|
 * | `plan` | `flows`, `config`, `include_tags`, `exclude_tags`, `env`, `workspace`, `app_id` | `groups`: the flows, in the order they run, each with its `path` and, for a browser, its `url`; `workspace`, when asked for: the `files` to take along, under `root`, their `config` and the `env` the flows are given |
 *
 * The client reports each run to analytics itself, and the engine reports nothing.
 */
fun main() {
    // stdout carries the API and nothing else. Whatever prints from here on, this process's own notices or
    // a library's banner, goes to stderr, which the client leaves on the terminal.
    val channel = System.out
    System.setOut(System.err)

    LogConfig.configure(logFileName = null, printToConsole = false)
    // What this process prints for a person goes to stderr, in colour only when that is a terminal.
    Ansi.setEnabled(DisableAnsiMixin.isTerminal(2))

    // Keeps the JVM out of the macOS dock, as for every other command.
    System.setProperty("apple.awt.UIElement", "true")
    Dependencies.install()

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
    exitProcess(0)
}
