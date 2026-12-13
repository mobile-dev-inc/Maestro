package maestro.cli.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.nio.file.Path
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
 * Something an engine tells that is not an answer: what a request is doing while it is carried out, in which
 * case it names the [request], or something that happened beside any request.
 */
internal class EngineEvent(val name: String, val request: Long?, val data: JsonObject)

/**
 * An engine's API: what the client asks of an engine for the part of a command that takes flows or devices,
 * and the only way into an engine. `test` asks which flows there are, and for one run after another. The MCP
 * server is one process for the whole session, and the engine does the work on devices. For `cloud` the
 * upload is the client's to make, and which flows there are and what they need is the engine's to say.
 *
 * The engine runs as a process, started by the first request and kept for the ones after it, so that it stays
 * connected to the devices it has been asked about. The two talk over the engine's stdin and stdout, one JSON
 * object a line:
 *
 *     -> {"id": 1, "method": "hierarchy", "params": {"device": "emulator-5554"}}
 *     <- {"id": 1, "result": {"hierarchy": "..."}}
 *     <- {"id": 2, "error": {"message": "..."}}
 *     <- {"event": "command", "request": 3, "data": {...}}
 *
 * The methods and events are laid down in `README.md`, beside this file, for any engine.
 */
internal class EngineApi(private val startEngine: () -> Process) : AutoCloseable {

    /**
     * The API of [engine], as it is installed. [logs] is a folder for the engine to keep its log in, and
     * [verbose] has it print the log as well.
     */
    constructor(engine: Engine, logs: Path? = null, verbose: Boolean = false) :
        this({ EngineProcess(engine).startApi(logs, verbose) })

    private val listeners = CopyOnWriteArrayList<(EngineEvent) -> Unit>()
    private val lock = Any()
    private var connection: Connection? = null
    private var closed = false

    init {
        // However this process ends, the engine is told, and is given the time to close its device sessions.
        Runtime.getRuntime().addShutdownHook(Thread({ close() }, "close-engine-api"))
    }

    /**
     * Asks the engine for [method] and waits for its answer, however long that takes: a run lasts as long as
     * its flow. Throws [EngineApiException] with the engine's message when it answers with an error.
     *
     * [onEvent] is told what the engine says about this request while it carries it out, in the order it says
     * it, and has been told all of it by the time the answer is returned.
     */
    fun call(
        method: String,
        params: JsonObject = JsonObject(emptyMap()),
        onEvent: ((EngineEvent) -> Unit)? = null,
    ): JsonObject = connection().call(method, params, onEvent)

    /** Calls [receive] with every event the engine sends, whichever request it is about, in the order they are sent. */
    fun onEvent(receive: (EngineEvent) -> Unit): AutoCloseable {
        listeners += receive
        return AutoCloseable { listeners -= receive }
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
        private val told = ConcurrentHashMap<Long, (EngineEvent) -> Unit>()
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

        fun call(method: String, params: JsonObject, onEvent: ((EngineEvent) -> Unit)?): JsonObject {
            val id = ids.incrementAndGet()
            val answer = CompletableFuture<JsonObject>()
            pending[id] = answer
            onEvent?.let { told[id] = it }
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
                told.remove(id)
                throw stopped()
            }

            val response = try {
                answer.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            } finally {
                told.remove(id)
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
                    val request = (message["request"] as? JsonPrimitive)?.longOrNull
                    val said = EngineEvent(event, request, message["data"] as? JsonObject ?: JsonObject(emptyMap()))
                    // A listener that fails is no reason to stop hearing the engine.
                    (listOfNotNull(request?.let { told[it] }) + listeners).forEach { tell ->
                        runCatching { tell(said) }
                            .onFailure { System.err.println("Could not take in what the Maestro engine said ($event): $it") }
                    }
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
