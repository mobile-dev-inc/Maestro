package maestro.cli.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** A request the engine could not carry out. The message is the engine's own, worded for whoever asked. */
internal class EngineApiException(message: String) : Exception(message)

/**
 * An engine's API: what the client asks of an engine to serve a command of its own, where handing the whole
 * invocation over would not do. The MCP server is such a command: it is one process for the whole session, and
 * the engine does the work on devices. `cloud` is another: the upload is the client's to make, and which
 * flows there are and what they need is the engine's to say.
 *
 * The engine runs as a process, started by the first request and kept for the ones after it, so that it stays
 * connected to the devices it has been asked about. The two talk over the engine's stdin and stdout, one JSON
 * object a line:
 *
 *     -> {"id": 1, "method": "hierarchy", "params": {"device": "emulator-5554"}}
 *     <- {"id": 1, "result": {"hierarchy": "..."}}
 *     <- {"id": 2, "error": {"message": "..."}}
 *     <- {"event": "viewer", "data": {...}}
 *
 * The methods and events are laid down in `README.md`, beside this file, for any engine.
 */
internal class EngineApi(private val startEngine: () -> Process) : AutoCloseable {

    /** The API of [engine], as it is installed. */
    constructor(engine: Engine) : this({ EngineProcess(engine).startApi() })

    private class Listener(val event: String, val receive: (JsonObject) -> Unit)

    private val listeners = CopyOnWriteArrayList<Listener>()
    private val lock = Any()
    private var connection: Connection? = null
    private var closed = false

    init {
        // However this process ends, the engine is told, and is given the time to close its device sessions.
        Runtime.getRuntime().addShutdownHook(Thread({ close() }, "close-engine-api"))
    }

    /**
     * Asks the engine for [method] and waits for its answer, however long that takes: a run lasts as long as
     * its flows. Throws [EngineApiException] with the engine's message when it answers with an error.
     */
    fun call(method: String, params: JsonObject = JsonObject(emptyMap())): JsonObject =
        connection().call(method, params)

    /** Calls [receive] with the data of every [event] the engine sends, in the order they are sent. */
    fun onEvent(event: String, receive: (JsonObject) -> Unit): AutoCloseable {
        val listener = Listener(event, receive)
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    /** Starts the engine without waiting for it, so that the first request does not have to. */
    fun startInBackground() {
        thread(name = "engine-start", isDaemon = true) { runCatching { connection() } }
    }

    /** Ends the engine: closes its stdin, which is how it is told, and waits for it to close its sessions. */
    override fun close() {
        val open = synchronized(lock) {
            closed = true
            connection.also { connection = null }
        }
        open?.close()
    }

    private fun connection(): Connection {
        synchronized(lock) {
            if (closed) throw EngineApiException("The Maestro engine has been shut down")
            connection?.takeIf { it.alive }?.let { return it }
            // No engine yet, or the last one died. A new one has lost the old one's device sessions, and opens
            // them again as it is asked about each device.
            val process = try {
                startEngine()
            } catch (e: IOException) {
                throw EngineApiException("Could not start the Maestro engine: ${e.message}")
            }
            return Connection(process).also { connection = it }
        }
    }

    private inner class Connection(private val process: Process) {
        private val writer = process.outputStream.bufferedWriter(Charsets.UTF_8)
        private val pending = ConcurrentHashMap<Long, CompletableFuture<JsonObject>>()
        private val ids = AtomicLong()

        @Volatile
        var alive = true
            private set

        init {
            thread(name = "engine-api", isDaemon = true) {
                try {
                    process.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                        runCatching { receive(line) }
                            .onFailure { System.err.println("[engine-api] failed on a line from the engine: $it") }
                    }
                } catch (_: IOException) {
                    // The engine's end of the pipe is gone, which the finally block deals with.
                } finally {
                    alive = false
                    pending.keys.toList().forEach { id -> pending.remove(id)?.completeExceptionally(stopped()) }
                }
            }
        }

        fun call(method: String, params: JsonObject): JsonObject {
            val id = ids.incrementAndGet()
            val answer = CompletableFuture<JsonObject>()
            pending[id] = answer
            // The reader may have seen the engine go just before this request was added.
            if (!alive) pending.remove(id)?.completeExceptionally(stopped())

            val request = buildJsonObject {
                put("id", id)
                put("method", method)
                put("params", params)
            }.toString()
            try {
                synchronized(writer) {
                    writer.write(request)
                    writer.write("\n")
                    writer.flush()
                }
            } catch (e: IOException) {
                pending.remove(id)
                throw stopped()
            }

            val response = try {
                answer.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
            (response["error"] as? JsonObject)?.let { error ->
                throw EngineApiException((error["message"] as? JsonPrimitive)?.contentOrNull ?: "The Maestro engine failed")
            }
            return response["result"] as? JsonObject ?: JsonObject(emptyMap())
        }

        fun close() {
            runCatching { synchronized(writer) { writer.close() } }
            if (!process.waitFor(CLOSE_SECONDS, TimeUnit.SECONDS)) {
                process.destroy()
                if (!process.waitFor(KILL_SECONDS, TimeUnit.SECONDS)) process.destroyForcibly()
            }
        }

        private fun receive(line: String) {
            val message = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull()
            val id = (message?.get("id") as? JsonPrimitive)?.longOrNull
            val event = (message?.get("event") as? JsonPrimitive)?.contentOrNull
            when {
                message != null && id != null -> pending.remove(id)?.complete(message)
                message != null && event != null -> {
                    val data = message["data"] as? JsonObject ?: JsonObject(emptyMap())
                    listeners.filter { it.event == event }.forEach { it.receive(data) }
                }
                // Not the API's: something in the engine printed straight to its stdout. It was meant for a
                // person, so it goes where the engine's other output goes.
                else -> System.err.println(line)
            }
        }

        private fun stopped() = EngineApiException(
            "The Maestro engine stopped before it answered. The next request starts it again; " +
                "anything it printed on its way out is in this process's stderr."
        )
    }

    private companion object {
        /** How long an engine gets to close its device sessions once it is told to end, before it is stopped. */
        const val CLOSE_SECONDS = 10L
        const val KILL_SECONDS = 5L
    }
}
