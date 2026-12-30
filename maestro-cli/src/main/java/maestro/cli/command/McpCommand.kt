package maestro.cli.command

import maestro.cli.analytics.Analytics
import picocli.CommandLine
import java.util.concurrent.Callable
import maestro.cli.mcp.runMaestroMcpServer
import maestro.cli.mcp.viewer.McpViewerServer
import java.io.File
import maestro.cli.util.WorkingDirectory

private val SOURCE_PATTERN = Regex("[a-z0-9_-]{1,64}")

internal fun parseSource(raw: String): String? = raw.lowercase().takeIf(SOURCE_PATTERN::matches)

@CommandLine.Command(
    name = "mcp",
    description = [
        "Starts the Maestro MCP server, exposing Maestro device and automation commands as Model Context Protocol (MCP) tools over STDIO for LLM agents and automation clients."
    ],
)
class McpCommand : Callable<Int> {
    @CommandLine.Option(
        names = ["--working-dir"],
        description = ["Base working directory for resolving files"]
    )
    private var workingDir: File? = null

    @CommandLine.Option(
        names = ["--no-viewer"],
        description = ["Do not start the Maestro Viewer HTTP server."]
    )
    private var noViewer: Boolean = false

    @CommandLine.Option(
        names = ["--viewer-port"],
        description = ["Port for the Maestro Viewer HTTP server. Defaults to a free local port."]
    )
    private var viewerPort: Int? = null

    // A setter so the source is known at parse time, before the command-run event fires.
    @CommandLine.Parameters(
        arity = "0..1",
        paramLabel = "<source>",
        description = ["Where this install came from, sent with anonymous analytics. Ignored unless 1-64 letters, digits, _ or -."]
    )
    private fun setSource(source: String) {
        Analytics.source = parseSource(source)
    }

    override fun call(): Int {
        if (workingDir != null) {
            WorkingDirectory.baseDir = workingDir!!.absoluteFile
        }

        val viewer = if (noViewer) {
            null
        } else {
            // The viewer is optional: if it can't start, serve MCP without it rather than exit.
            try {
                McpViewerServer.start(viewerPort)
            } catch (e: Exception) {
                System.err.println("Maestro Viewer not started, continuing without it: ${e.message ?: e}")
                null
            }
        }

        try {
            runMaestroMcpServer(viewerUrl = viewer?.let { "http://127.0.0.1:${it.port}/" })
        } finally {
            viewer?.close()
        }
        return 0
    }
}
