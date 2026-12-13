package maestro.cli.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * What came of asking an engine to start a device, its `start_device`: see `README.md`, beside this file.
 * Either the device is up, and [deviceId] is what the engine calls it, or something has to be installed
 * first, which is [missing].
 */
internal class DeviceStart(val deviceId: String?, val missing: Missing?) {

    /** A system image that is not installed, and the command that installs it, as its arguments. */
    class Missing(val systemImage: String, val install: List<String>)

    companion object {

        /**
         * Asks [engine] to start [device], one that it lists as not connected, or without one a device like
         * the [options] ask for, which are the engine's own. Throws [EngineApiException].
         */
        fun ask(engine: EngineApi, device: String? = null, options: JsonObject = JsonObject(emptyMap())): DeviceStart {
            val result = engine.call("start_device", buildJsonObject {
                device?.let { put("device", it) }
                if (options.isNotEmpty()) put("options", options)
            })
            return DeviceStart(
                deviceId = result.text("device_id"),
                missing = (result["missing"] as? JsonObject)?.let { missing ->
                    Missing(
                        systemImage = missing.text("system_image").orEmpty(),
                        install = (missing["install"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                    )
                },
            )
        }

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
