package maestro.cli.engineapi

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import maestro.cli.mcp.McpMaestroSessionManager
import maestro.cli.mcp.tools.ViewHierarchyFormatters
import maestro.device.DeviceService
import okio.Buffer
import java.io.File
import java.util.Base64

internal fun engineApiMethods(sessions: McpMaestroSessionManager): Map<String, EngineApiMethod> = mapOf<String, EngineApiMethod>(
    "devices" to { _ -> devices() },
    "hierarchy" to { params -> hierarchy(sessions, params.device()) },
    "screenshot" to { params -> screenshot(sessions, params.device()) },
    "run" to { params -> RunMethod.run(sessions, params) },
    "prepare_upload" to { params -> UploadMethod.prepare(params) },
)

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

internal fun JsonObject.stringMap(key: String): Map<String, String> =
    (this[key] as? JsonObject).orEmpty()
        .mapNotNull { (name, value) -> (value as? JsonPrimitive)?.contentOrNull?.let { name to it } }
        .toMap()

internal fun JsonObject.optionalFile(key: String): File? = string(key)?.let(::File)

internal fun JsonObject.file(key: String): File = optionalFile(key) ?: throw EngineApiError("$key is required")

internal fun JsonObject.device(): String =
    string("device")?.takeIf { it.isNotBlank() } ?: throw EngineApiError("device is required")

/** The devices Maestro can run on: those that are up, then those that could be started. */
private fun devices(): JsonObject {
    return try {
        val availableDevices = DeviceService.listAvailableForLaunchDevices(includeWeb = true)
        val connectedDevices = DeviceService.listConnectedDevices()

        val allDevices = buildJsonArray {
            connectedDevices.forEach { device ->
                addJsonObject {
                    put("device_id", device.instanceId)
                    put("name", device.description)
                    put("platform", device.platform.name.lowercase())
                    put("type", device.deviceType.name.lowercase())
                    put("connected", true)
                }
            }

            availableDevices.forEach { device ->
                val alreadyConnected = connectedDevices.any { it.instanceId == device.modelId }
                if (!alreadyConnected) {
                    addJsonObject {
                        put("device_id", device.modelId)
                        put("name", device.description)
                        put("platform", device.platform.name.lowercase())
                        put("type", device.deviceType.name.lowercase())
                        put("connected", false)
                    }
                }
            }
        }

        buildJsonObject { put("devices", allDevices) }
    } catch (e: Exception) {
        throw EngineApiError("Failed to list devices: ${e.message}")
    }
}

private fun hierarchy(sessions: McpMaestroSessionManager, deviceId: String): JsonObject {
    val hierarchy = try {
        sessions.withSession(deviceId) { session ->
            val viewHierarchy = runBlocking { session.maestro.viewHierarchy() }
            ViewHierarchyFormatters.extractCompactJsonOutput(viewHierarchy.root, session.platform)
        }
    } catch (e: Exception) {
        throw EngineApiError("Failed to inspect screen: ${e.message}")
    }
    return buildJsonObject { put("hierarchy", hierarchy) }
}

private fun screenshot(sessions: McpMaestroSessionManager, deviceId: String): JsonObject {
    val png = try {
        sessions.withSession(deviceId) { session ->
            val buffer = Buffer()
            runBlocking { session.maestro.takeScreenshot(buffer, true) }
            buffer.readByteArray()
        }
    } catch (e: Exception) {
        throw EngineApiError("Failed to take screenshot: ${e::class.simpleName}: ${e.message}")
    }
    return buildJsonObject { put("png", Base64.getEncoder().encodeToString(png)) }
}
