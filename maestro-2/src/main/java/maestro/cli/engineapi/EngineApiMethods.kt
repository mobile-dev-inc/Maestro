package maestro.cli.engineapi

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import maestro.cli.mcp.tools.ViewHierarchyFormatters
import maestro.device.Device
import maestro.device.DeviceService
import okio.Buffer
import java.io.File
import java.util.Base64

internal fun engineApiMethods(sessions: DeviceSessions): Map<String, EngineApiMethod> = mapOf<String, EngineApiMethod>(
    "devices" to { params, _ -> devices(params.options()) },
    "hierarchy" to { params, _ -> hierarchy(sessions, params.device(), params.options()) },
    "screenshot" to { params, _ -> screenshot(sessions, params.device(), params.options()) },
    "run" to { params, emit -> RunMethod.run(sessions, params, emit) },
    "plan" to { params, _ -> PlanMethod.plan(params) },
    "check_syntax" to { params, _ -> CheckSyntaxMethod.check(params) },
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

/** What the user asked of this engine in particular, which the client hands on without reading. */
internal fun JsonObject.options(): JsonObject = this["options"] as? JsonObject ?: JsonObject(emptyMap())

internal fun JsonObject.device(): String =
    string("device")?.takeIf { it.isNotBlank() } ?: throw EngineApiError("device is required")

/**
 * The devices Maestro can run on, in the order they are found: those that are up, and those that could be
 * started. `model` and `os` say which kind of device each is, and are empty where that is not known.
 *
 * Among the `options`, `host` and `port` say where the Android devices are, when not on this machine.
 */
private fun devices(options: JsonObject): JsonObject {
    return try {
        // A browser is not up until a flow opens it, so it is listed once, as a device that could be started.
        val devices = DeviceService.listDevices(
            includeWeb = false,
            host = options.string("host"),
            port = (options["port"] as? JsonPrimitive)?.intOrNull,
        ) +
            DeviceService.listWebDevices().filterIsInstance<Device.AvailableForLaunch>()
        val connected = devices.filterIsInstance<Device.Connected>().map { it.instanceId }.toSet()

        val allDevices = buildJsonArray {
            devices.forEach { device ->
                val id = when (device) {
                    is Device.Connected -> device.instanceId
                    // One that is up is listed as that.
                    is Device.AvailableForLaunch -> device.modelId.takeUnless { it in connected } ?: return@forEach
                }
                addJsonObject {
                    put("device_id", id)
                    put("name", device.description)
                    put("platform", device.platform.name.lowercase())
                    put("type", device.deviceType.name.lowercase())
                    put("connected", device is Device.Connected)
                    put("model", device.deviceSpec.model)
                    put("os", device.deviceSpec.os)
                }
            }
        }

        buildJsonObject { put("devices", allDevices) }
    } catch (e: Exception) {
        throw EngineApiError("Failed to list devices: ${e.message}")
    }
}

private fun hierarchy(sessions: DeviceSessions, deviceId: String, options: JsonObject): JsonObject {
    val hierarchy = try {
        sessions.withSession(deviceId, options) { session ->
            val viewHierarchy = runBlocking { session.maestro.viewHierarchy() }
            ViewHierarchyFormatters.extractCompactJsonOutput(viewHierarchy.root, session.platform)
        }
    } catch (e: Exception) {
        throw EngineApiError("Failed to inspect screen: ${e.message}")
    }
    return buildJsonObject { put("hierarchy", hierarchy) }
}

private fun screenshot(sessions: DeviceSessions, deviceId: String, options: JsonObject): JsonObject {
    val png = try {
        sessions.withSession(deviceId, options) { session ->
            val buffer = Buffer()
            runBlocking { session.maestro.takeScreenshot(buffer, true) }
            buffer.readByteArray()
        }
    } catch (e: Exception) {
        throw EngineApiError("Failed to take screenshot: ${e::class.simpleName}: ${e.message}")
    }
    return buildJsonObject { put("png", Base64.getEncoder().encodeToString(png)) }
}
