package maestro.cli.mcp.tools

import kotlinx.serialization.json.*
import maestro.cli.auth.ApiKey
import maestro.cli.api.ApiClient

object GetCloudRunStatusTool {
    internal fun handle(arguments: JsonObject?): CloudToolResult {
        val originalOut = System.out
        System.setOut(System.err)
        return try {
            val uploadId = arguments?.get("upload_id")?.jsonPrimitive?.content
            val projectId = arguments?.get("project_id")?.jsonPrimitive?.content
            val includeFlowResults = arguments?.get("include_flow_results")
                ?.jsonPrimitive?.booleanOrNull ?: false

            if (uploadId.isNullOrBlank()) {
                return errorResult("upload_id is required")
            }
            if (projectId.isNullOrBlank()) {
                return errorResult("project_id is required")
            }

            val apiKey = ApiKey.getToken()
            if (apiKey.isNullOrBlank()) {
                return errorResult(
                    "Not authenticated with Maestro Cloud. Run `maestro login` in your terminal to authenticate " +
                        "via your browser, then retry this request. For non-interactive setups, set MAESTRO_CLOUD_API_KEY."
                )
            }

            val apiUrl = System.getenv("MAESTRO_CLOUD_API_URL")
                ?: System.getenv("MAESTRO_API_URL")
                ?: "https://api.copilot.mobile.dev"
            val client = ApiClient(apiUrl)

            val status = try {
                client.uploadStatus(apiKey, uploadId, projectId)
            } catch (e: ApiClient.ApiException) {
                return errorResult(
                    "Failed to fetch cloud run status (HTTP ${e.statusCode}) for upload_id=${uploadId}"
                )
            }

            val result = buildJsonObject {
                put("success", true)
                put("upload_id", status.uploadId)
                put("status", status.status.name)
                put("completed", status.completed)
                status.startTime?.let { put("started_at", it) }
                status.totalTime?.let { put("total_time_ms", it) }
                status.appPackageId?.let { put("app_package_id", it) }
                put("was_app_launched", status.wasAppLaunched)
                if (includeFlowResults) {
                    putJsonArray("flows") {
                        status.flows.forEach { flow ->
                            addJsonObject {
                                put("name", flow.name)
                                put("status", flow.status.name)
                                flow.startTime?.let { put("started_at", it) }
                                flow.totalTime?.let { put("total_time_ms", it) }
                                if (flow.errors.isNotEmpty()) {
                                    putJsonArray("errors") {
                                        flow.errors.forEach { add(it) }
                                    }
                                }
                            }
                        }
                    }
                }
            }.toString()

            CloudToolResult(result)
        } catch (e: Exception) {
            CloudToolResult("Failed to get cloud run status: ${e.message ?: e.javaClass.simpleName}", isError = true)
        } finally {
            System.setOut(originalOut)
        }
    }

    private fun errorResult(message: String): CloudToolResult {
        return CloudToolResult(message, isError = true)
    }
}