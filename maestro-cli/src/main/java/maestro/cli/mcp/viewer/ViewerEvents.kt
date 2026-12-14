package maestro.cli.mcp.viewer

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import maestro.cli.engine.EngineEvent
import maestro.cli.engine.FlowRun
import java.util.concurrent.atomic.AtomicInteger

/**
 * Puts what an engine tells of its runs the way the viewer's page reads it.
 *
 * The page reads a run as snapshots: every command of the flow that was written in a file, with its state,
 * sent again whenever anything changes. It tells commands apart by a number that goes up from run to run, so
 * that the rows of an earlier run stay above those of the next. It draws taps, swipes and typed text over the
 * screen, and is told of a device when the engine has connected to it.
 */
internal class ViewerEvents(
    /** Shared by every engine the viewer shows, so that the numbers go up whichever engine ran. */
    private val nextCommandId: AtomicInteger = AtomicInteger(),
) {

    private class Row(val commandId: String, val yaml: String, val depth: Int, var status: String = "pending", var error: String? = null)

    /** The rows of each run that is going, by the request that runs it and then by the engine's id for the command. */
    private val runs = HashMap<Long?, LinkedHashMap<String, Row>>()

    /** What the page is to be told for [event], as JSON, or null when it is nothing. */
    @Synchronized
    fun forPage(event: EngineEvent): String? = when (event.name) {
        "connected" -> connected(event.data)
        "flow" -> {
            val rows = LinkedHashMap<String, Row>()
            FlowRun.flow(event.data).commands.forEach { seed(rows, it, depth = 0) }
            runs[event.request] = rows
            snapshot(rows)
        }
        "command" -> command(event)
        "action" -> action(event.data)
        else -> null
    }

    private fun connected(data: JsonObject): String = buildJsonObject {
        val platform = data.text("platform")
        put("type", "maestro.connected")
        put("platform", platform)
        // Null for a device the viewer does not show the screen of, such as a browser.
        put("deviceType", StreamDeviceType.forDevice(platform, data.text("type"))?.wire)
        put("deviceId", data.text("device_id"))
    }.toString()

    private fun seed(rows: LinkedHashMap<String, Row>, command: FlowRun.Command, depth: Int) {
        if (command.yaml != null) {
            rows[command.id] = Row(nextCommandId.incrementAndGet().toString(), command.yaml, depth)
        }
        command.commands?.forEach { seed(rows, it, depth + 1) }
    }

    private fun command(event: EngineEvent): String? {
        val update = FlowRun.update(event.data) ?: return null
        val rows = runs[event.request] ?: return null
        val row = rows[update.id] ?: return null
        row.status = when (update.status) {
            FlowRun.Status.RUNNING -> "started"
            FlowRun.Status.COMPLETED -> "completed"
            FlowRun.Status.FAILED -> "failed"
            // A command that may fail and did is one the user expected to miss, and reads as skipped.
            FlowRun.Status.WARNED, FlowRun.Status.SKIPPED -> "skipped"
            // A command about to run again keeps what it was until it does, and the rest is not about its state.
            FlowRun.Status.PENDING, null -> return null
        }
        row.error = update.error
        if (update.status == FlowRun.Status.FAILED) {
            // The flow ends here. What had not run will not, and is not left looking as if it might.
            rows.values.filter { it.status == "pending" }.forEach { it.status = "skipped" }
        }
        return snapshot(rows)
    }

    private fun snapshot(rows: Map<String, Row>): String = buildJsonObject {
        put("type", "maestro.flow_state")
        putJsonArray("commands") {
            rows.values.forEach { row ->
                addJsonObject {
                    put("commandId", row.commandId)
                    put("yaml", row.yaml)
                    put("depth", row.depth)
                    put("status", row.status)
                    put("errorMessage", row.error?.let(::JsonPrimitive) ?: JsonNull)
                }
            }
        }
    }.toString()

    private fun action(data: JsonObject): String? = buildJsonObject {
        when (data.text("type")) {
            "tap" -> {
                put("type", "driver.tap")
                put("status", data["status"] ?: JsonNull)
                put("point", data["point"] ?: JsonNull)
            }
            "swipe" -> {
                put("type", "driver.swipe")
                put("status", data["status"] ?: JsonNull)
                put("start", data["start"] ?: JsonNull)
                put("end", data["end"] ?: JsonNull)
                put("durationMs", data["duration_ms"] ?: JsonNull)
            }
            "input_text" -> {
                put("type", "driver.input_text")
                put("status", data["status"] ?: JsonNull)
                put("textLength", data["text_length"] ?: JsonNull)
            }
            else -> return null
        }
    }.toString()

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
