package maestro.cli.mcp

import io.modelcontextprotocol.kotlin.sdk.server.RegisteredTool
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import maestro.cli.engine.EngineApis
import maestro.cli.mcp.tools.ListDevicesTool
import maestro.cli.mcp.tools.TakeScreenshotTool
import maestro.cli.mcp.tools.RunTool
import maestro.cli.mcp.tools.InspectScreenTool
import maestro.cli.mcp.tools.CheatSheetTool
import maestro.cli.mcp.tools.CloudTools
import maestro.cli.mcp.tools.OpenMaestroViewerTool
import maestro.cli.mcp.viewer.withViewerHint
import maestro.cli.util.WorkingDirectory
import java.io.PrintStream
import java.util.logging.LogManager

private val LOCAL_INSTRUCTIONS = """
    Maestro MCP authors, edits and runs UI tests via declarative YAML flows on Android emulators, iOS simulators, Chromium browsers, or Maestro Cloud. Use when the user wants to write, run, or debug a mobile or web UI test, reproduce a bug, or self-validate a user-facing change you just built.

    Every local tool (`take_screenshot`, `inspect_screen`, `run`) needs a `device_id` from `list_devices` first.

    Docs: https://docs.maestro.dev/llms.txt. Call `cheat_sheet` before authoring unfamiliar commands, required args, nested properties, conditionals, or multi-screen flows.

    ## Local workflow

    `list_devices` -> `inspect_screen` -> `run`.

    1. `list_devices`: pick a `device_id` (mobile simulator/emulator, or `chromium` for web). If empty, ask the user to boot one. Use only IDs returned.
    2. `inspect_screen`: fetch the current screen's view hierarchy before targeting elements. Use `take_screenshot` when a visual helps. Re-inspect after any UI change.
    3. `run`: pass exactly one of `{ yaml }` (inline, preferred for exploration), `{ files }`, or `{ dir, include_tags, exclude_tags }`. Always include `device_id`. Pass `env` for flow variables. `run` validates syntax.

    Mobile flows declare `appId` and start with `launchApp`; web flows declare `url` and start with `openLink`. `include_tags`/`exclude_tags` are bare names without `@`. Prefer one full flow over many single-command calls.
""".trimIndent()

private val CLOUD_INSTRUCTIONS = """
    ## Cloud workflow

    `list_cloud_devices` -> `run_on_cloud` -> `get_cloud_run_status` (poll).

    `list_cloud_devices` returns valid `{device_model, device_os}` pairs. Pass them verbatim; never lowercase, reformat, or infer. `run_on_cloud` submits a flow or folder, returns `upload_id`, `project_id`, and a dashboard URL (async). Poll `get_cloud_run_status` every 60s until `status` is terminal (SUCCESS, ERROR, CANCELED, WARNING). `describe_cloud_run`: a `run_id`'s (not `upload_id`) metadata + artifacts. Tags only apply with a folder. No tool lists past runs.

    Auth: `maestro login` (or `MAESTRO_CLOUD_API_KEY` for non-interactive). Never echo the API key.
""".trimIndent()

/** The same in fewer words, to leave room for [MAESTRO_3_INSTRUCTIONS] under the cap on instructions. */
private val CLOUD_INSTRUCTIONS_IN_BRIEF = """
    ## Cloud workflow

    `list_cloud_devices` -> `run_on_cloud` -> `get_cloud_run_status` (poll).

    Pass `{device_model, device_os}` pairs from `list_cloud_devices` verbatim. `run_on_cloud` is async: poll `get_cloud_run_status` every 60s until `status` is terminal (SUCCESS, ERROR, CANCELED, WARNING). `describe_cloud_run` takes a `run_id`, not an `upload_id`.

    Auth: `maestro login` (or `MAESTRO_CLOUD_API_KEY` for non-interactive). Never echo the API key.
""".trimIndent()

private val MAESTRO_3_INSTRUCTIONS = """
    ## Maestro 3

    A workspace whose `config.yaml` says `version: 3` holds Maestro 3 flows, written differently. For those use `inspect_screen3` and `cheat_sheet3`, and pass `version: 3` with inline `yaml`.
""".trimIndent()

/** What an MCP client is told of the server. Clients cut instructions off at 2 KB. */
internal val INSTRUCTIONS = LOCAL_INSTRUCTIONS + "\n\n" + CLOUD_INSTRUCTIONS

/** The instructions where Maestro 3 is installed, and its tools are there. */
internal val INSTRUCTIONS_WITH_MAESTRO_3 =
    LOCAL_INSTRUCTIONS + "\n\n" + MAESTRO_3_INSTRUCTIONS + "\n\n" + CLOUD_INSTRUCTIONS_IN_BRIEF

// Captures the real stdout so the MCP protocol channel stays pristine even after
// `claimMcpStdout()` routes `System.out` to stderr. Defaults to `System.out` for
// test/dev paths that invoke `runMaestroMcpServer()` without going through main().
private var mcpProtocolOut: PrintStream = System.out

/**
 * Must run before any MCP-adjacent class loads: static init (kotlin-logging banner,
 * third-party println-on-load) writes to whatever stdout is at that moment and corrupts
 * the JSON-RPC handshake for strict clients like Claude Desktop.
 */
internal fun claimMcpStdout() {
    mcpProtocolOut = System.out
    System.setOut(System.err)
}

/**
 * Nothing a library logs is for the MCP client to read. The MCP SDK and Ktor log through SLF4J, which this
 * distribution binds to nothing. Netty does not accept that and falls back to java.util.logging, which prints
 * to stderr until its handlers are taken away.
 */
internal fun silenceLibraryLogging() {
    LogManager.getLogManager().reset()
}

/**
 * Serves MCP on stdin and stdout until the client at the other end closes the session.
 *
 * The server and its tools are this process's. What a tool does on a device is an engine's, asked for through
 * [engines]: this process never links against an engine, so it can serve whichever one a call needs. Where
 * Maestro 3 is installed, the tools that are named for it are there too.
 */
internal fun runMaestroMcpServer(engines: EngineApis, viewerUrl: String? = null) {
    val maestro3 = engines.maestro3 != null
    val server = Server(
        serverInfo = Implementation(
            name = "maestro",
            version = "1.0.0"
        ),
        options = ServerOptions(
            capabilities = ServerCapabilities(
                tools = ServerCapabilities.Tools(listChanged = true)
            )
        ),
        instructions = if (maestro3) INSTRUCTIONS_WITH_MAESTRO_3 else INSTRUCTIONS
    )

    server.addTools(mcpTools(engines, viewerUrl))

    val transport = StdioServerTransport(
        System.`in`.asSource().buffered(),
        mcpProtocolOut.asSink().buffered()
    )

    System.err.println("MCP Server: Started. Waiting for messages. Working directory: ${WorkingDirectory.baseDir}")

    runBlocking {
        val session = server.createSession(transport)
        val done = Job()
        session.onClose { done.complete() }
        done.join()
    }
}

/**
 * The tools of the server. Devices are listed and screenshots taken by Maestro 2. `run` and `run_on_cloud`
 * ask the engine their flows are written for. A screen and the syntax of flows belong to no workspace, so
 * there is a tool for each engine: `inspect_screen` and `cheat_sheet` for Maestro 2, and `inspect_screen3`
 * and `cheat_sheet3` for Maestro 3, where it is installed.
 */
internal fun mcpTools(engines: EngineApis, viewerUrl: String? = null): List<RegisteredTool> {
    val maestro3 = engines.maestro3 != null
    return listOfNotNull(
        ListDevicesTool.create(engines.maestro2),
        TakeScreenshotTool.create(engines.maestro2),
        RunTool.create(engines),
        InspectScreenTool.create(engines.maestro2),
        InspectScreenTool.createForMaestro3(engines).takeIf { maestro3 },
        CheatSheetTool.create(),
        CheatSheetTool.createForMaestro3(engines).takeIf { maestro3 },
    ).withViewerHint(viewerUrl) + listOf(
        OpenMaestroViewerTool.create(viewerUrl),
    ) + CloudTools.create(engines)
}
