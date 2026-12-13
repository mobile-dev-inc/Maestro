package maestro.cli.engineapi

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import maestro.cli.Dependencies
import maestro.cli.DisableAnsiMixin
import maestro.cli.report.TestDebugReporter
import maestro.debuglog.DebugLogStore
import maestro.debuglog.LogConfig
import org.jline.jansi.Ansi
import kotlin.system.exitProcess

/**
 * The engine API: what the maestro client asks of an engine to serve a command of its own, such as the MCP
 * server, `cloud` or `check-syntax`, where handing the whole invocation to the engine would not do.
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
 *     -> {"id": 3, "method": "run", "params": {"device": "emulator-5554", "flow": "/flows/login.yaml"}}
 *     <- {"event": "command", "request": 3, "data": {"id": "2", "status": "running"}}
 *     <- {"id": 3, "result": {"status": "passed", "duration_ms": 4210}}
 *
 * What the client asks and what an engine answers is the client's to lay down, for any engine: see
 * `maestro-cli/src/main/java/maestro/cli/engine/README.md`. The methods are in [engineApiMethods].
 *
 * What is this engine's own in them: `check_syntax` takes `format` among its `options`, `TEXT` or `JSON`
 * (see [CheckSyntaxMethod]), `hierarchy` answers with the compact JSON that the MCP server's
 * `inspect_screen` describes, and the `options` of the methods that work on a device say how it is
 * connected to (see [DeviceSessions]) and how a flow is run (see [RunMethod]).
 *
 * The client reports each run to analytics itself, and the engine reports nothing.
 */
fun main(args: Array<String>) {
    // stdout carries the API and nothing else. Whatever prints from here on, this process's own notices or
    // a library's banner, goes to stderr, which the client leaves on the terminal.
    val channel = System.out
    System.setOut(System.err)

    // How the client starts this process says where its log goes: `--logs <folder>` keeps it there, as
    // maestro.log, with what the drivers log, and `--verbose` prints it as well.
    val logs = args.indexOf("--logs").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }
    val verbose = "--verbose" in args
    if (logs != null) {
        TestDebugReporter.install(debugOutputPathAsString = logs, flattenDebugOutput = true, printToConsole = verbose)
    } else {
        LogConfig.configure(logFileName = null, printToConsole = verbose)
    }
    // What this process prints for a person goes to stderr, in colour only when that is a terminal.
    Ansi.setEnabled(DisableAnsiMixin.isTerminal(2))

    // Keeps the JVM out of the macOS dock, as for every other command.
    System.setProperty("apple.awt.UIElement", "true")
    Dependencies.install()

    val sessions = DeviceSessions()
    val server = EngineApiServer(System.`in`, channel, engineApiMethods(sessions))
    sessions.onConnected = { session ->
        server.emit("connected", buildJsonObject {
            put("device_id", session.deviceId)
            put("platform", session.platform)
            put("type", session.type)
        })
    }
    try {
        server.serve()
    } finally {
        sessions.close()
    }
    DebugLogStore.finalizeRun()
    exitProcess(0)
}
