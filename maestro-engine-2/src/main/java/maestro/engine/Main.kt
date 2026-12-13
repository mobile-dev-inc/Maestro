package maestro.engine

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import maestro.engine.api.DeviceSessions
import maestro.engine.api.EngineApiServer
import maestro.engine.api.engineApiMethods
import maestro.engine.util.Dependencies
import maestro.engine.report.TestDebugReporter
import maestro.debuglog.DebugLogStore
import maestro.debuglog.LogConfig
import org.jline.jansi.Ansi
import org.jline.nativ.CLibrary
import org.jline.nativ.Kernel32
import kotlin.system.exitProcess

/**
 * The Maestro 2 engine, which is a program that serves the engine API and does nothing else: what the maestro
 * client asks of an engine for the part of a command that takes flows or devices. The client defines the
 * command line and runs every command, and an engine has none of its own.
 *
 * The client starts it with at most `--logs <folder>` and `--verbose`, and talks to it over stdin and stdout:
 * see [EngineApiServer] for how, and [engineApiMethods] for what it can be asked.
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
    Ansi.setEnabled(isTerminal(2))

    // Keeps the JVM out of the macOS dock.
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

/** Whether the standard stream [fd] is a terminal: 1 for stdout, 2 for stderr. */
private fun isTerminal(fd: Int): Boolean {
    // CLibrary is POSIX-only; Windows uses Kernel32 instead.
    return try {
        if (System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            Kernel32.isatty(fd) != 0
        } else {
            CLibrary.isatty(fd) != 0
        }
    } catch (_: Throwable) {
        System.console() != null
    }
}
