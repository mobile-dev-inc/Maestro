package maestro.cli.mcp.tools

import io.modelcontextprotocol.kotlin.sdk.server.RegisteredTool
import io.modelcontextprotocol.kotlin.sdk.types.*
import kotlinx.serialization.json.*
import maestro.cli.engine.EngineApi
import maestro.cli.util.WorkingDirectory

/**
 * The Maestro Cloud tools.
 *
 * What they are is defined here, with the rest of the MCP server. What they do still runs in the Maestro 2
 * engine, where the cloud code is, through its `cloud_tool` method. They move here with the cloud commands.
 */
internal object CloudTools {

    fun create(engine: EngineApi): List<RegisteredTool> =
        listOf(listCloudDevices, runOnCloud, getCloudRunStatus, describeCloudRun).map { tool ->
            RegisteredTool(tool) { request -> call(engine, tool.name, request.arguments) }
        }

    private fun call(engine: EngineApi, name: String, arguments: JsonObject?): CallToolResult {
        return try {
            val result = engine.call(
                "cloud_tool",
                buildJsonObject {
                    put("name", name)
                    put("arguments", arguments ?: JsonObject(emptyMap()))
                    // The tools resolve app and flow paths in this server's working directory.
                    put("working_dir", WorkingDirectory.baseDir.absolutePath)
                },
            )
            val content = listOf(TextContent(result.getValue("text").jsonPrimitive.content))
            if (result.getValue("is_error").jsonPrimitive.boolean) {
                CallToolResult(content = content, isError = true)
            } else {
                CallToolResult(content = content)
            }
        } catch (e: Exception) {
            failureResult("Failed to call $name", e)
        }
    }

    private val listCloudDevices = Tool(
        name = "list_cloud_devices",
        description = "List device models and OS versions available on Maestro Cloud. " +
            "Call this before `run_on_cloud` to discover valid `device_model` / `device_os` pairs. " +
            "OS versions are returned in the exact case the cloud API expects (e.g. `iOS-17-5`, `android-34`).",
        inputSchema = ToolSchema(
            properties = buildJsonObject { },
            required = emptyList()
        )
    )

    private val runOnCloud = Tool(
        name = "run_on_cloud",
        description = "Submit a Maestro flow (or folder of flows) to Maestro Cloud for execution on cloud devices. " +
            "Returns immediately with an upload_id and dashboard URL. Use get_cloud_run_status to poll for results. " +
            "Requires Maestro Cloud authentication: run `maestro login` (recommended), or set MAESTRO_CLOUD_API_KEY for non-interactive use.",
        inputSchema = ToolSchema(
            properties = buildJsonObject {
                putJsonObject("app_file") {
                    put("type", "string")
                    put("description", "Path to the app binary (.apk, .ipa, or .zip). Absolute or relative to the current working directory.")
                }
                putJsonObject("flows") {
                    put("type", "string")
                    put("description", "Path to a single flow file or a folder containing flows. Absolute or relative to the current working directory.")
                }
                putJsonObject("name") {
                    put("type", "string")
                    put("description", "Optional human-readable name for this upload.")
                }
                putJsonObject("project_id") {
                    put("type", "string")
                    put("description", "Optional Maestro Cloud project ID. If omitted and the account has exactly one project, it is auto-selected; if the account has multiple projects, this parameter is required.")
                }
                putJsonObject("env") {
                    put("type", "object")
                    put("description", "Optional map of environment variables to inject into the flows (e.g. {\"APP_ID\": \"com.example.app\"}).")
                    putJsonObject("additionalProperties") {
                        put("type", "string")
                    }
                }
                putJsonObject("include_tags") {
                    put("type", "array")
                    put("description", "Only run flows that have any of these tags.")
                    putJsonObject("items") { put("type", "string") }
                }
                putJsonObject("exclude_tags") {
                    put("type", "array")
                    put("description", "Skip flows that have any of these tags.")
                    putJsonObject("items") { put("type", "string") }
                }
                putJsonObject("device_model") {
                    put("type", "string")
                    put("description", "Cloud device model (e.g. `iPhone-17-Pro`, `pixel_6`). Call `list_cloud_devices` for valid values.")
                }
                putJsonObject("device_os") {
                    put("type", "string")
                    put("description", "Cloud device OS version, case-sensitive (e.g. `iOS-17-5`, `android-34`). Call `list_cloud_devices` for valid values.")
                }
                putJsonObject("priority") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("low", "normal", "high").forEach { add(it) } }
                    put("description", "Optional queue priority of this upload within the organization. Higher priority flows start before lower priority flows waiting in the queue. Defaults to `normal`.")
                }
            },
            required = listOf("app_file", "flows")
        )
    )

    private val getCloudRunStatus = Tool(
        name = "get_cloud_run_status",
        description = "Fetch the current status and (optionally) per-flow results of a Maestro Cloud upload. " +
            "Use with the upload_id and project_id returned by run_on_cloud. " +
            "Requires Maestro Cloud authentication: run `maestro login` (recommended), or set MAESTRO_CLOUD_API_KEY for non-interactive use.",
        inputSchema = ToolSchema(
            properties = buildJsonObject {
                putJsonObject("upload_id") {
                    put("type", "string")
                    put("description", "The upload_id returned by run_on_cloud.")
                }
                putJsonObject("project_id") {
                    put("type", "string")
                    put("description", "The project_id the upload was submitted to (also returned by run_on_cloud).")
                }
                putJsonObject("include_flow_results") {
                    put("type", "boolean")
                    put("description", "If true, include the per-flow breakdown once the run has completed. Default false.")
                }
            },
            required = listOf("upload_id", "project_id")
        )
    )

    private val describeCloudRun = Tool(
        name = "describe_cloud_run",
        description = "Fetch metadata and artifacts for a single Maestro Cloud run by its run_id. " +
            "Returns run status, failure reason, device spec, timing, and `artifacts` — the run's individually-" +
            "stored files, each with a directly-downloadable signed `url` (e.g. screen recording and device logs). " +
            "Set `include_archive` to additionally get `artifactsArchive`: a single zip of the ENTIRE run — " +
            "everything, including the screenshots and, for failed/warned steps, the view hierarchy (none of " +
            "which are in the individual `artifacts` list) — as a direct url; omit it for a faster response. " +
            "Signed URLs expire: individual files after ~7 days, but the archive after only ~15 minutes — so " +
            "request the archive (include_archive=true) when it's actually needed and hand over a fresh link, and call the tool again for a new link if one has expired. " +
            "When you present the result, make both options clear to the user: the individual files listed in " +
            "`artifacts` (recording, logs), or the complete archive — call again with include_archive=true — for " +
            "everything including screenshots and, for failed/warned steps, the view hierarchy. " +
            "IMPORTANT: run_id is the per-flow run id from a dashboard run URL, NOT the upload_id returned by " +
            "run_on_cloud. Older runs created before run-scoped artifact storage return no artifacts. " +
            "Requires Maestro Cloud authentication: run `maestro login` (recommended), or set MAESTRO_CLOUD_API_KEY for non-interactive use.",
        inputSchema = ToolSchema(
            properties = buildJsonObject {
                putJsonObject("run_id") {
                    put("type", "string")
                    put("description", "The per-flow run id from a dashboard run URL (NOT the upload_id from run_on_cloud).")
                }
                putJsonObject("include_archive") {
                    put("type", "boolean")
                    put("description", "When true, also build and include the whole-run zip (bundles everything the run produced, incl. the screenshots and, for failed/warned steps, the view hierarchy — not in the individual `artifacts` list) as an `artifactsArchive` artifact. Its signed URL is short-lived (~15 min), so request it only when the archive is needed and use/hand off the fresh link promptly. Slower to build; defaults to false.")
                }
            },
            required = listOf("run_id")
        )
    )
}
