package maestro.flowexecutor.maestro3.deviceadapter

import com.fasterxml.jackson.databind.ObjectMapper
import dev.mobile.devicecore.prototype.api.ScreenElement
import dev.mobile.devicecore.prototype.api.ScreenRead

private val json = ObjectMapper()

/**
 * The elements device-core read from the screen, as JSON, or null when it could not read the screen. An element
 * is written with the names a selector can find it by and where it is.
 *
 * @param pixels turns device-core's coordinates into pixels of the screenshot, or null when that cannot be done.
 * An element's `bounds` are then null: the elements are still worth having, and bounds in another unit are not.
 */
internal fun hierarchyJson(read: ScreenRead, pixels: Pixels?): String? =
    when (read) {
        is ScreenRead.Elements -> json.writeValueAsString(mapOf("elements" to read.elements.map { it.asJson(pixels) }))
        is ScreenRead.Unreadable -> null
    }

private fun ScreenElement.asJson(pixels: Pixels?): Map<String, Any?> =
    mapOf(
        "text" to text,
        "label" to label,
        "placeholder" to placeholder,
        "id" to id,
        "bounds" to pixels?.bounds(bounds)?.let { mapOf("x" to it.x, "y" to it.y, "width" to it.width, "height" to it.height) },
        "insideOf" to insideOf,
    )
