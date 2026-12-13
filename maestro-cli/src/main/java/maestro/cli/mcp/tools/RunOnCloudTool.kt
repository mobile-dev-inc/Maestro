package maestro.cli.mcp.tools

import kotlinx.serialization.json.*
import maestro.cli.CliError
import maestro.cli.api.ApiClient
import maestro.cli.auth.ApiKey
import maestro.cli.cloud.UploadEngine
import maestro.cli.command.UploadPriority
import maestro.cli.util.WorkingDirectory
import maestro.cli.view.TestSuiteStatusView
import maestro.utils.TempFileHandler
import java.io.ByteArrayInputStream

object RunOnCloudTool {
    /** [engine] checks and packages the flows and the app, which are the engine's to know. */
    internal fun handle(arguments: JsonObject?, engine: UploadEngine): CloudToolResult {
        val originalOut = System.out
        val originalIn = System.`in`
        System.setOut(System.err)
        // Redirect stdin to an empty stream so ApiClient.upload's interactive
        // trial-not-started Scanner branch cannot hang waiting for user input
        // that can never arrive (stdin is the MCP client's request pipe,
        // already captured by the MCP server before this swap). The server
        // keeps its own reference to the real System.in, so this does not
        // affect the MCP channel.
        System.setIn(ByteArrayInputStream(ByteArray(0)))
        return try {
            val appFileArg = arguments?.get("app_file")?.jsonPrimitive?.content
            val flowsArg = arguments?.get("flows")?.jsonPrimitive?.content
            val name = arguments?.get("name")?.jsonPrimitive?.content
            val projectIdArg = arguments?.get("project_id")?.jsonPrimitive?.content
            val envParam = arguments?.get("env")?.jsonObject
            val includeTags = arguments?.get("include_tags")?.jsonArray?.mapNotNull {
                it.jsonPrimitive.contentOrNull
            } ?: emptyList()
            val excludeTags = arguments?.get("exclude_tags")?.jsonArray?.mapNotNull {
                it.jsonPrimitive.contentOrNull
            } ?: emptyList()
            val deviceModel = arguments?.get("device_model")?.jsonPrimitive?.contentOrNull
            val deviceOs = arguments?.get("device_os")?.jsonPrimitive?.contentOrNull
            val priorityArg = arguments?.get("priority")?.jsonPrimitive?.contentOrNull

            if (appFileArg.isNullOrBlank()) {
                return errorResult("app_file is required")
            }
            if (flowsArg.isNullOrBlank()) {
                return errorResult("flows is required")
            }
            val priority = priorityArg?.let {
                UploadPriority.fromApiName(it)
                    ?: return errorResult("Unknown priority '$it'. Use one of: ${UploadPriority.apiNames}.")
            }

            val apiKey = ApiKey.getToken()
            if (apiKey.isNullOrBlank()) {
                return errorResult(
                    "Not authenticated with Maestro Cloud. Run `maestro login` in your terminal to authenticate " +
                        "via your browser, then retry this request. For non-interactive setups, set MAESTRO_CLOUD_API_KEY."
                )
            }

            val appFile = WorkingDirectory.resolve(appFileArg)
            if (!appFile.exists()) {
                return errorResult("App file not found: ${appFile.absolutePath}")
            }
            val flowsFile = WorkingDirectory.resolve(flowsArg)
            if (!flowsFile.exists()) {
                return errorResult("Flows path not found: ${flowsFile.absolutePath}")
            }

            val apiUrl = System.getenv("MAESTRO_CLOUD_API_URL")
                ?: System.getenv("MAESTRO_API_URL")
                ?: "https://api.copilot.mobile.dev"
            val client = ApiClient(apiUrl)

            val projectId = if (!projectIdArg.isNullOrBlank()) {
                projectIdArg
            } else {
                val projects = try {
                    client.getProjects(apiKey)
                } catch (e: ApiClient.ApiException) {
                    return errorResult(
                        "Failed to list Maestro Cloud projects (HTTP ${e.statusCode}). " +
                            "Project auto-pick requires a session token from `maestro login`; " +
                            "MAESTRO_CLOUD_API_KEY is project-scoped and cannot list projects. " +
                            "Either run `maestro login`, or pass project_id explicitly in this tool call."
                    )
                } catch (e: Exception) {
                    return errorResult("Failed to list Maestro Cloud projects: ${e.message}")
                }
                when (projects.size) {
                    0 -> return errorResult(
                        "No Maestro Cloud projects found for this account. Create one at https://app.maestro.dev."
                    )
                    1 -> projects[0].id
                    else -> return errorResult(
                        "Multiple Maestro Cloud projects found. Pass project_id explicitly. Available: " +
                            projects.joinToString(", ") { "${it.id}:${it.name}" }
                    )
                }
            }

            val response = TempFileHandler().use { temp ->
                val upload = try {
                    engine.prepare(
                        UploadEngine.Request(
                            flows = flowsFile,
                            appFile = appFile,
                            includeTags = includeTags,
                            excludeTags = excludeTags,
                            env = envParam?.mapValues { it.value.jsonPrimitive.content }.orEmpty(),
                        ),
                        temp.createTempDirectory().toPath(),
                    )
                } catch (e: CliError) {
                    // What the engine found wrong with the flows or the app, in its own words.
                    return errorResult(e.message.orEmpty())
                }

                client.upload(
                    authToken = apiKey,
                    appFile = upload.app?.toPath(),
                    workspaceZip = upload.workspace,
                    uploadName = name,
                    mappingFile = null,
                    repoOwner = null,
                    repoName = null,
                    branch = null,
                    commitSha = null,
                    pullRequestId = null,
                    env = envParam?.mapValues { it.value.jsonPrimitive.content },
                    includeTags = includeTags,
                    excludeTags = excludeTags,
                    disableNotifications = false,
                    projectId = projectId,
                    deviceModel = deviceModel,
                    deviceOs = deviceOs,
                    androidApiLevel = null,
                    priority = priority,
                )
            }

            val url = TestSuiteStatusView.uploadUrl(projectId, response.appId, response.uploadId, client.domain)

            val result = buildJsonObject {
                put("success", true)
                put("upload_id", response.uploadId)
                put("project_id", projectId)
                put("app_id", response.appId)
                response.appBinaryId?.let { put("app_binary_id", it) }
                if (response.warnings.isNotEmpty()) {
                    putJsonArray("warnings") { response.warnings.forEach { add(JsonPrimitive(it)) } }
                }
                put("url", url)
                put("status", "PENDING")
                put("message", "Upload submitted. Use get_cloud_run_status with this upload_id and project_id to poll for results.")
            }.toString()

            CloudToolResult(result)
        } catch (e: Exception) {
            classifyUploadFailure(e)
        } finally {
            System.setOut(originalOut)
            System.setIn(originalIn)
        }
    }

    private fun errorResult(message: String): CloudToolResult {
        return CloudToolResult(message, isError = true)
    }

    /**
     * Translate an [Exception] from `client.upload` into a user-facing error.
     *
     * The backend gates uploads on account subscription state and the CLI's
     * `ApiClient.upload` surfaces those as `CliError("Upload request failed
     * (403|402): <message>")` where the message includes phrases like "trial
     * has not started", "trial has expired", or "payment". It also has an
     * interactive Scanner branch for trial-not-started that cannot run under
     * MCP; we redirect stdin to an empty stream beforehand, which makes
     * `scanner.nextLine()` throw `NoSuchElementException`. Both paths land
     * here and should resolve to a single clean message that points the user
     * at `app.maestro.dev` rather than leaking the raw CLI exception text.
     */
    private fun classifyUploadFailure(e: Exception): CloudToolResult {
        val message = e.message.orEmpty()
        val looksLikePlanIssue = e is java.util.NoSuchElementException ||
            listOf("trial", "payment", "subscription", "has not started", "has expired")
                .any { message.contains(it, ignoreCase = true) }
        return if (looksLikePlanIssue) {
            errorResult(
                "Your Maestro Cloud account is not ready to run flows on cloud devices. " +
                    "This typically means your free trial has not started (or has expired), " +
                    "or there's a payment issue. Start your free trial or manage your " +
                    "subscription at https://app.maestro.dev, then retry this request."
            )
        } else {
            errorResult("Failed to submit cloud run: ${message.ifBlank { e.javaClass.simpleName }}")
        }
    }
}