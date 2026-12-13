package maestro.cli.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.nio.file.Path
import java.time.Instant

/**
 * One flow, run on one device: the `run` of the engine API, see `README.md`, beside this file.
 *
 * A flow that failed has an [error]. What it takes to run several flows, in which order and on which devices,
 * is the client's to decide.
 */
internal class FlowRun(
    val passed: Boolean,
    val durationMs: Long,
    val error: Failure?,
    /** The recording of the screen that was asked for. */
    val recording: Recording? = null,
) {

    /** A recording of a device's screen: when it began, and how long it went on. */
    class Recording(val startedAt: Instant, val durationMs: Long)

    /**
     * Why a flow failed. [message] says it in a line or a few. A flow that failed at one of its commands names
     * the [command]. The engine may have a [hint] of what may help, to show beside the message, and a [detail]:
     * what went wrong as it reads best at a terminal, to show in the message's place.
     */
    class Failure(val message: String, val command: String?, val hint: String?, val detail: String?)

    class Request(
        val device: String,
        /** The flow, as a file. Without it, [yaml] is the flow. */
        val flow: File? = null,
        val yaml: String? = null,
        /** What the flow is given. */
        val env: Map<String, String> = emptyMap(),
        /** A folder for the files the run leaves. Without it, it leaves none. */
        val artifacts: Path? = null,
        /** What the user asked of the engine in particular, and what its `plan` asked to be handed back. */
        val options: JsonObject = JsonObject(emptyMap()),
        /** A file to record the screen of the device to while the flow runs. Not every engine records. */
        val recording: Path? = null,
    )

    /** What a run tells while it goes. */
    interface Listener {
        /** Once, before anything runs. */
        fun onFlow(flow: Flow) {}

        /** Each time something about a command changes. */
        fun onCommand(update: CommandUpdate) {}

        /** Each time something is done to the screen, as it starts and as it ends. It is for a viewer to draw. */
        fun onAction(action: JsonObject) {}
    }

    /** A flow as it starts: what it runs before its commands, its commands, and what it runs after them. */
    class Flow(val name: String, val onStart: List<Command>, val commands: List<Command>, val onComplete: List<Command>)

    /**
     * A command of a flow. [text] describes it, and [yaml] is how it was written, when it was written in a
     * file. One that is [hidden] is not for showing, such as the configuration a flow starts with. A command
     * that runs others has them as its [commands], which one that runs no others has none of, with what the
     * flow it runs has before and after them, [onStart] and [onComplete], when it has such.
     */
    class Command(
        val id: String,
        val text: String,
        val yaml: String?,
        val hidden: Boolean,
        val onStart: List<Command>?,
        val commands: List<Command>?,
        val onComplete: List<Command>?,
    )

    enum class Status { PENDING, RUNNING, COMPLETED, FAILED, WARNED, SKIPPED }

    /** Something worth telling about a command. Its [level] is `info` or `warning`, or `none` once it no longer holds. */
    class Insight(val level: String, val message: String)

    /**
     * What is new about the command [id]. Whatever is null is as it was.
     *
     * A command that the flow was not listed with is one the engine runs besides those of the file. The first
     * update about it says its [text], and whether it is [hidden].
     */
    class CommandUpdate(
        val id: String,
        val status: Status?,
        /** What failed it. */
        val error: String?,
        /** How long it ran, once it has ended. */
        val durationMs: Long?,
        /** How it reads once its scripts are evaluated. */
        val text: String?,
        val runs: Int?,
        val logs: List<String>?,
        val insight: Insight?,
        val hidden: Boolean? = null,
    )

    companion object {

        /** Throws [EngineApiException] when the engine could not run the flow at all, such as on no device. */
        fun run(engine: EngineApi, request: Request, listener: Listener = object : Listener {}): FlowRun {
            val result = engine.call(
                "run",
                buildJsonObject {
                    put("device", request.device)
                    request.flow?.let { put("flow", it.absolutePath) }
                    request.yaml?.let { put("yaml", it) }
                    putJsonObject("env") { request.env.forEach { (name, value) -> put(name, value) } }
                    request.artifacts?.let { put("artifacts", it.toAbsolutePath().toString()) }
                    if (request.options.isNotEmpty()) put("options", request.options)
                    request.recording?.let { put("recording", it.toAbsolutePath().toString()) }
                },
            ) { event ->
                when (event.name) {
                    "flow" -> listener.onFlow(flow(event.data))
                    "command" -> update(event.data)?.let(listener::onCommand)
                    "action" -> listener.onAction(event.data)
                }
            }
            val error = result["error"] as? JsonObject
            val recording = result["recording"] as? JsonObject
            return FlowRun(
                passed = result.text("status") == "passed",
                durationMs = (result["duration_ms"] as? JsonPrimitive)?.longOrNull ?: 0,
                error = error?.let {
                    Failure(it.text("message") ?: "The flow failed", it.text("command"), it.text("hint"), it.text("detail"))
                },
                recording = recording?.let {
                    Recording(
                        startedAt = Instant.ofEpochMilli((it["started_at"] as? JsonPrimitive)?.longOrNull ?: return@let null),
                        durationMs = (it["duration_ms"] as? JsonPrimitive)?.longOrNull ?: 0,
                    )
                },
            )
        }

        /** The flow a `flow` event tells of. */
        fun flow(data: JsonObject): Flow = Flow(
            name = data.text("name").orEmpty(),
            onStart = data.commands("on_start").orEmpty(),
            commands = data.commands("commands").orEmpty(),
            onComplete = data.commands("on_complete").orEmpty(),
        )

        /** What a `command` event tells of, or null when it names no command. */
        fun update(data: JsonObject): CommandUpdate? {
            val status = data.text("status")
            return CommandUpdate(
                id = data.text("id") ?: return null,
                status = Status.entries.firstOrNull { it.name.equals(status, ignoreCase = true) },
                error = data.text("error"),
                durationMs = (data["duration_ms"] as? JsonPrimitive)?.longOrNull,
                text = data.text("text"),
                runs = (data["runs"] as? JsonPrimitive)?.intOrNull,
                logs = (data["logs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                insight = (data["insight"] as? JsonObject)?.let { Insight(it.text("level").orEmpty(), it.text("message").orEmpty()) },
                hidden = (data["hidden"] as? JsonPrimitive)?.booleanOrNull,
            )
        }

        private fun JsonObject.commands(key: String): List<Command>? =
            (this[key] as? JsonArray)?.filterIsInstance<JsonObject>()?.map { command ->
                Command(
                    id = command.text("id").orEmpty(),
                    text = command.text("text").orEmpty(),
                    yaml = command.text("yaml"),
                    hidden = (command["hidden"] as? JsonPrimitive)?.booleanOrNull == true,
                    onStart = command.commands("on_start"),
                    commands = command.commands("commands"),
                    onComplete = command.commands("on_complete"),
                )
            }

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
