package maestro.cli.command

import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApis
import maestro.cli.engine.Engines
import maestro.cli.engine.EngineProcess
import maestro.cli.mcp.claimMcpStdout
import maestro.cli.mcp.runMaestroMcpServer
import maestro.cli.mcp.silenceLibraryLogging
import maestro.cli.mcp.viewer.McpViewerServer
import maestro.cli.util.WorkingDirectory
import picocli.CommandLine
import java.io.File
import java.util.concurrent.Callable

@CommandLine.Command(
    name = "mcp",
    description = [
        "Starts the Maestro MCP server, exposing Maestro device and automation commands as Model Context Protocol (MCP) tools over STDIO for LLM agents and automation clients."
    ],
)
internal class McpCommand(
    /** Asked for the work on devices. See [EngineApi]. */
    private val engines: Engines,
) : Callable<Int> {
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

    override fun call(): Int {
        // The server's stdout is the protocol's, and has to be claimed before anything gets to print on it.
        claimMcpStdout()
        silenceLibraryLogging()
        // Screenshots are scaled with AWT, which would otherwise put this JVM in the macOS dock.
        System.setProperty("apple.awt.UIElement", "true")

        if (workingDir != null) {
            WorkingDirectory.baseDir = workingDir!!.absoluteFile
        }

        EngineApis(engines) { engine -> EngineApi { EngineProcess(engine).startApi() } }.use { apis ->
            // An engine takes a moment to start. Starting Maestro 2 now, rather than when the first tool is
            // called, keeps that moment out of the agent's way. Maestro 3 starts when something asks for it.
            apis.maestro2.startInBackground()

            val viewer = if (noViewer) {
                null
            } else {
                McpViewerServer.start(viewerPort, apis.maestro2, alsoShown = listOfNotNull(apis.maestro3))
            }

            try {
                runMaestroMcpServer(apis, viewerUrl = viewer?.let { "http://127.0.0.1:${it.port}/" })
            } finally {
                viewer?.close()
            }
        }
        return 0
    }
}
