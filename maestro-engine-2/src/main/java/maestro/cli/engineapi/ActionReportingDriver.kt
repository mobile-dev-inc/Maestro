package maestro.cli.engineapi

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import maestro.Driver
import maestro.Point
import maestro.SwipeDirection

/**
 * Tells [report] of what is done to the screen: each tap, swipe and text that is typed, as it starts and as it
 * ends. They are the `action` events of a run, which is what lets a viewer draw them over the screen. Every
 * other [Driver] method passes through untouched.
 *
 * Points are given as fractions of the screen, from 0 to 1.
 */
internal class ActionReportingDriver(
    private val delegate: Driver,
    private val platform: String,
    private val report: (JsonObject) -> Unit,
) : Driver by delegate {

    private val screenDimensions: Pair<Int, Int> by lazy {
        val info = delegate.deviceInfo()
        info.widthGrid to info.heightGrid
    }

    override fun tap(point: Point) = reporting("tap", { putPoint("point", point) }) {
        delegate.tap(point)
    }

    override fun swipe(start: Point, end: Point, durationMs: Long) = reporting("swipe", { putSwipe(start, end, durationMs) }) {
        delegate.swipe(start, end, durationMs)
    }

    override fun swipe(swipeDirection: SwipeDirection, durationMs: Long) {
        val (start, end) = swipePoints(swipeDirection)
        reporting("swipe", { putSwipe(start, end, durationMs) }) {
            delegate.swipe(swipeDirection, durationMs)
        }
    }

    override fun swipe(elementPoint: Point, direction: SwipeDirection, durationMs: Long) {
        val end = swipeEndPoint(elementPoint, direction)
        reporting("swipe", { putSwipe(elementPoint, end, durationMs) }) {
            delegate.swipe(elementPoint, direction, durationMs)
        }
    }

    override fun inputText(text: String) = reporting("input_text", { put("text_length", text.length) }) {
        delegate.inputText(text)
    }

    private fun <T> reporting(type: String, describe: JsonObjectBuilder.() -> Unit, call: () -> T): T {
        fun report(status: String) = report(buildJsonObject {
            put("type", type)
            put("status", status)
            describe()
        })
        report("started")
        return try {
            val result = call()
            report("completed")
            result
        } catch (error: Throwable) {
            report("failed")
            throw error
        }
    }

    private fun JsonObjectBuilder.putSwipe(start: Point, end: Point, durationMs: Long) {
        putPoint("start", start)
        putPoint("end", end)
        put("duration_ms", durationMs)
    }

    private fun JsonObjectBuilder.putPoint(key: String, point: Point) {
        val (width, height) = screenDimensions
        putJsonObject(key) {
            put("x", point.x.toDouble() / width)
            put("y", point.y.toDouble() / height)
        }
    }

    private fun swipePoints(direction: SwipeDirection): Pair<Point, Point> {
        val (width, height) = screenDimensions
        val upStartY = if (platform == "android") 0.5.asPercentOf(height) else 0.9.asPercentOf(height)
        return when (direction) {
            SwipeDirection.UP -> Point(0.5.asPercentOf(width), upStartY) to
                Point(0.5.asPercentOf(width), 0.1.asPercentOf(height))
            SwipeDirection.DOWN -> Point(0.5.asPercentOf(width), 0.2.asPercentOf(height)) to
                Point(0.5.asPercentOf(width), 0.9.asPercentOf(height))
            SwipeDirection.RIGHT -> Point(0.1.asPercentOf(width), 0.5.asPercentOf(height)) to
                Point(0.9.asPercentOf(width), 0.5.asPercentOf(height))
            SwipeDirection.LEFT -> Point(0.9.asPercentOf(width), 0.5.asPercentOf(height)) to
                Point(0.1.asPercentOf(width), 0.5.asPercentOf(height))
        }
    }

    private fun swipeEndPoint(start: Point, direction: SwipeDirection): Point {
        val (width, height) = screenDimensions
        return when (direction) {
            SwipeDirection.UP -> Point(start.x, 0.1.asPercentOf(height))
            SwipeDirection.DOWN -> Point(start.x, 0.9.asPercentOf(height))
            SwipeDirection.RIGHT -> Point(0.9.asPercentOf(width), start.y)
            SwipeDirection.LEFT -> Point(0.1.asPercentOf(width), start.y)
        }
    }

    private fun Double.asPercentOf(total: Int): Int = (this * total).toInt()
}
