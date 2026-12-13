package maestro.engine.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors

/** Tells the client something that happens while a request is carried out: an event, which names the request. */
internal typealias EngineApiEmit = (event: String, data: JsonObject) -> Unit

/** One method of the API: it is given the request's params and a way to say what happens meanwhile, and returns the result. */
internal typealias EngineApiMethod = (params: JsonObject, emit: EngineApiEmit) -> JsonObject

/** A failure whose message is what the caller should be told, as it is. */
internal class EngineApiError(message: String) : Exception(message)

/**
 * Serves the engine API over a pair of streams, one JSON object a line:
 *
 *     -> {"id": 1, "method": "hierarchy", "params": {"device": "emulator-5554"}}
 *     <- {"id": 1, "result": {"hierarchy": "..."}}
 *
 *     -> {"id": 2, "method": "screenshot", "params": {"device": "nope"}}
 *     <- {"id": 2, "error": {"message": "Failed to take screenshot: EngineError: Device with id nope is not connected"}}
 *
 *     -> {"id": 3, "method": "run", "params": {"device": "emulator-5554", "flow": "/flows/login.yaml"}}
 *     <- {"event": "command", "request": 3, "data": {"id": "2", "status": "running"}}
 *     <- {"id": 3, "result": {"status": "passed", "duration_ms": 4210}}
 *
 * What the client asks and what an engine answers is the client's to lay down, for any engine: see
 * `maestro-cli/src/main/java/maestro/cli/engine/README.md`. The methods are in [engineApiMethods].
 *
 * What is this engine's own in them: `check_syntax` takes `format` among its `options`, `TEXT` or `JSON`
 * (see [CheckSyntaxMethod]), `hierarchy` has forms of its own for a screen (see [HierarchyMethod]), and the
 * `options` of the methods that work on a device say how it is connected to (see [DeviceSessions]) and how a
 * flow is run (see [RunMethod]).
 *
 * Each request runs on a thread of its own, so a flow that takes a minute does not keep a screenshot waiting,
 * and answers go out as they are ready.
 */
internal class EngineApiServer(
    input: InputStream,
    output: OutputStream,
    private val methods: Map<String, EngineApiMethod>,
) {
    private val reader = input.bufferedReader(Charsets.UTF_8)
    private val writer = output.bufferedWriter(Charsets.UTF_8)
    private val requests = Executors.newCachedThreadPool { task ->
        Thread(task, "engine-api-request").apply { isDaemon = true }
    }

    /** Answers requests until the input ends. Requests still running then are left to the caller to abandon. */
    fun serve() {
        while (true) {
            val line = reader.readLine() ?: return
            if (line.isBlank()) continue
            val request = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull()
            val id = request?.get("id")
            if (request == null || id == null) {
                System.err.println("[engine-api] ignored a line that is not a request: ${line.take(200)}")
                continue
            }
            requests.execute { send(answer(id, request)) }
        }
    }

    /** Tells the client something that is not about any one request. */
    fun emit(event: String, data: JsonObject) {
        send(buildJsonObject {
            put("event", event)
            put("data", data)
        }.toString())
    }

    private fun answer(id: JsonElement, request: JsonObject): String {
        val response = try {
            val name = (request["method"] as? JsonPrimitive)?.contentOrNull
            val method = methods[name] ?: throw EngineApiError("Unknown method: $name")
            val result = method(request["params"] as? JsonObject ?: JsonObject(emptyMap())) { event, data ->
                send(buildJsonObject {
                    put("event", event)
                    put("request", id)
                    put("data", data)
                }.toString())
            }
            buildJsonObject {
                put("id", id)
                put("result", result)
            }
        } catch (e: Throwable) {
            // Whatever went wrong, the caller is waiting for an answer to this request.
            buildJsonObject {
                put("id", id)
                putJsonObject("error") { put("message", e.message ?: e.toString()) }
            }
        }
        return response.toString()
    }

    private fun send(line: String) {
        synchronized(writer) {
            try {
                writer.write(line)
                writer.write("\n")
                writer.flush()
            } catch (_: IOException) {
                // The client is gone. serve() finds that out from the input; a flow that is still running
                // must not fail on an event nobody is reading.
            }
        }
    }
}
