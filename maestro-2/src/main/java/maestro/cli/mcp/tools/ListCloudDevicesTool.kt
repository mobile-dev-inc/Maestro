package maestro.cli.mcp.tools

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import maestro.cli.api.ApiClient

// Resolves the same way `run_on_cloud` does so both tools hit the same host in one
// session; `EnvUtils.BASE_API_URL` alone ignores `MAESTRO_CLOUD_API_URL`.
private fun cloudApiUrl(): String =
    System.getenv("MAESTRO_CLOUD_API_URL")
        ?: System.getenv("MAESTRO_API_URL")
        ?: "https://api.copilot.mobile.dev"

object ListCloudDevicesTool {
    internal fun handle(): CloudToolResult {
        return try {
            val cloudDevices = ApiClient(cloudApiUrl()).listCloudDevices()

            val devices = buildJsonArray {
                cloudDevices.forEach { (platform, models) ->
                    models.forEach { (model, osVersions) ->
                        addJsonObject {
                            put("platform", platform)
                            put("model", model)
                            putJsonArray("supported_os") {
                                osVersions.forEach { add(JsonPrimitive(it)) }
                            }
                        }
                    }
                }
            }

            val result = buildJsonObject {
                put("devices", devices)
            }

            CloudToolResult(result.toString())
        } catch (e: ApiClient.ApiException) {
            val detail = e.statusCode?.let { "HTTP $it" } ?: "network error"
            CloudToolResult("Failed to list cloud devices ($detail). Check your network connection and retry.", isError = true)
        } catch (e: Exception) {
            CloudToolResult("Failed to list cloud devices: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }
}
