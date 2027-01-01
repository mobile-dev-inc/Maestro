package maestro.flowexecutor.maestro3.deviceadapter

import com.fasterxml.jackson.databind.ObjectMapper
import dev.mobile.devicecore.prototype.api.ScreenElement
import dev.mobile.devicecore.prototype.api.ScreenRead

private val json = ObjectMapper()

/**
 * The elements device-core read from the screen, as JSON, or null when it could not read the screen. An element
 * is written with the names a selector can find it by and where it is.
 */
internal fun hierarchyJson(read: ScreenRead): String? =
    when (read) {
        is ScreenRead.Elements -> json.writeValueAsString(mapOf("elements" to read.elements.map { it.asJson() }))
        is ScreenRead.Unreadable -> null
    }

private fun ScreenElement.asJson(): Map<String, Any?> =
    mapOf(
        "text" to text,
        "label" to label,
        "placeholder" to placeholder,
        "id" to id,
        "bounds" to mapOf("x" to bounds.x, "y" to bounds.y, "width" to bounds.width, "height" to bounds.height),
        "insideOf" to insideOf,
    )
