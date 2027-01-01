package maestro.flowexecutor.maestro3.deviceadapter

import dev.mobile.devicecore.prototype.api.Display
import dev.mobile.devicecore.prototype.api.Rect
import dev.mobile.devicecore.prototype.api.Screenshot
import maestro.flowexecutor.maestro3.interpreter.Bounds
import maestro.flowexecutor.maestro3.interpreter.Point
import kotlin.math.roundToInt
import dev.mobile.devicecore.prototype.api.Point as DevicePoint

/**
 * Turns device-core's device coordinates into pixels of a screenshot. device-core reports every box and point in
 * device coordinates, which are pixels on Android and points on iOS, and evidence and the hierarchy file give
 * pixels, so that a box can be drawn on the screenshot beside it. This is the only place that converts.
 *
 * @property perDeviceCoordinate how many screenshot pixels one device coordinate is: 1 on Android, and the
 * screen's scale on iOS.
 */
internal class Pixels(private val perDeviceCoordinate: Double) {
    /** [box] in pixels. Its edges are rounded, not its size, so two boxes that touch still touch. */
    fun bounds(box: Rect): Bounds {
        val left = scaled(box.x)
        val top = scaled(box.y)
        return Bounds(x = left, y = top, width = scaled(box.x + box.width) - left, height = scaled(box.y + box.height) - top)
    }

    /** [at] in pixels. */
    fun point(at: DevicePoint): Point = Point(x = scaled(at.x), y = scaled(at.y))

    private fun scaled(deviceCoordinate: Int): Int = (deviceCoordinate * perDeviceCoordinate).roundToInt()

    companion object {
        /**
         * The conversion for a device whose display is [display] and whose full-screen screenshot is [screenshot].
         *
         * @throws IllegalArgumentException when the screenshot is not the shape of the display, as device-core
         * says of one taken across a turn of the screen.
         */
        fun of(display: Display, screenshot: Screenshot): Pixels =
            Pixels(display.screenshotPxPerUnit(screenshot.widthPx, screenshot.heightPx))
    }
}
