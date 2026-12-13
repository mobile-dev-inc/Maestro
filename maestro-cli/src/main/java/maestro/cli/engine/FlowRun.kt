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

/**
 * One flow, run on one device: the `run` of the engine API, see `README.md`, beside this file.
 *
 * A flow that failed has an [error]. What it takes to run several flows, in which order and on which devices,
 * is the client's to decide.
 */
internal class FlowRun(val passed: Boolean, val durationMs: Long, val error: Failure?) {

    /** Why a flow failed: its [message], and a [detail] when there is more to tell a person, to show in its place. */
    class Failure(val message: String, val detail: String?)

    class Request(
        val device: String,
        /** The flow, as a file. Without it, [yaml] is the flow. */
        val flow: File? = null,
        val yaml: String? = null,
        /** What the flow is given. */
        val env: Map<String, String> = emptyMap(),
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
     * that runs others has them as its [commands], with what the flow it runs has before and after them.
     */
    class Command(
        val id: String,
        val text: String,
        val yaml: String?,
        val hidden: Boolean,
        val onStart: List<Command>,
        val commands: List<Command>,
        val onComplete: List<Command>,
    )

    enum class Status { PENDING, RUNNING, COMPLETED, FAILED, WARNED, SKIPPED }

    class Insight(val level: String, val message: String)

    /** What is new about the command [id]. Whatever is null is as it was. */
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
                },
            ) { event ->
                when (event.name) {
                    "flow" -> listener.onFlow(flow(event.data))
                    "command" -> update(event.data)?.let(listener::onCommand)
                    "action" -> listener.onAction(event.data)
                }
            }
            val error = result["error"] as? JsonObject
            return FlowRun(
                passed = result.text("status") == "passed",
                durationMs = (result["duration_ms"] as? JsonPrimitive)?.longOrNull ?: 0,
                error = error?.let { Failure(it.text("message") ?: "The flow failed", it.text("detail")) },
            )
        }

        /** The flow a `flow` event tells of. */
        fun flow(data: JsonObject): Flow = Flow(
            name = data.text("name").orEmpty(),
            onStart = data.commands("on_start"),
            commands = data.commands("commands"),
            onComplete = data.commands("on_complete"),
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
            )
        }

        private fun JsonObject.commands(key: String): List<Command> =
            (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map { command ->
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
