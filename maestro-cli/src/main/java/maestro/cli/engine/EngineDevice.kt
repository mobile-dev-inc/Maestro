package maestro.cli.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** A device an engine can run flows on: one that is up, or one that it could start. */
internal class EngineDevice(
    val id: String,
    /** What a person would call it. */
    val name: String,
    /** `android`, `ios` or `web`. */
    val platform: String,
    /** `real`, `simulator`, `emulator` or `browser`. */
    val type: String,
    /** Whether it is up. One that is not would have to be started first. */
    val connected: Boolean,
    /** Which kind of device it is and the system on it, named as Maestro Cloud names them. Empty when not known. */
    val model: String,
    val os: String,
) {

    companion object {
        /** The devices [engine] finds, in the order it finds them: its `devices`. Throws [EngineApiException]. */
        fun list(engine: EngineApi): List<EngineDevice> =
            (engine.call("devices")["devices"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map { device ->
                fun text(key: String) = (device[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
                EngineDevice(
                    id = text("device_id"),
                    name = text("name"),
                    platform = text("platform"),
                    type = text("type"),
                    connected = (device["connected"] as? JsonPrimitive)?.booleanOrNull == true,
                    model = text("model"),
                    os = text("os"),
                )
            }
    }
}
