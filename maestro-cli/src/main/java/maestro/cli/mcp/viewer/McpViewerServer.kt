package maestro.cli.mcp.viewer

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonValue
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.request.path
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import maestro.cli.engine.EngineApi
import maestro.cli.util.getFreePort
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal data class DeviceStreamState(
    val status: String,
    val platform: String? = null,
    val deviceId: String? = null,
    val streamUrl: String? = null,
    val message: String? = null,
)

// The subset of devices simulator-server can stream, plus the wire/CLI name for each.
// Mirrors simulator-server's subcommands; using an enum keeps invalid combinations
// (BROWSER, real iOS, etc.) unrepresentable at the call sites.
internal enum class StreamDeviceType(@JsonValue val wire: String) {
    ANDROID("android"),
    ANDROID_DEVICE("android_device"),
    IOS("ios"),
    ;

    companion object {
        @JvmStatic
        @JsonCreator
        fun fromWire(value: String): StreamDeviceType =
            entries.firstOrNull { it.wire == value }
                ?: throw IllegalArgumentException("Unknown StreamDeviceType: '$value'")

        /** For a device as an engine lists it: its `platform` and `type`. */
        fun forDevice(platform: String?, type: String?): StreamDeviceType? = when {
            platform == "android" && type == "emulator" -> ANDROID
            platform == "android" && type == "real" -> ANDROID_DEVICE
            platform == "ios" && type == "simulator" -> IOS
            else -> null
        }
    }
}

private data class DeviceStreamTarget(
    val platform: String,
    val deviceType: StreamDeviceType,
    val deviceId: String,
)

internal class McpViewerServer private constructor(
    val port: Int,
    private val server: ApplicationEngine,
    private val scope: CoroutineScope,
    private val deviceStream: DeviceStream,
    private val eventRegistration: AutoCloseable,
) : AutoCloseable {

    override fun close() {
        eventRegistration.close()
        scope.cancel()
        deviceStream.close()
        server.stop(0, 0)
    }

    companion object {
        private val ALLOWED_FETCH_SITES = setOf(null, "none", "same-origin")

        private fun readViewerHtml(): String =
            McpViewerServer::class.java.getResource("/mcp-viewer/index.html")?.readText()
                ?: "<!doctype html><p>Viewer resource missing — build the CLI first.</p>"

        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

        /**
         * [engine] is asked which devices there are. What it and each of [alsoShown] tell of their runs is
         * shown on the page.
         */
        fun start(port: Int? = null, engine: EngineApi, alsoShown: List<EngineApi> = emptyList()): McpViewerServer {
            val resolvedPort = port ?: getFreePort(host = "127.0.0.1")
            val mapper = jacksonObjectMapper()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            // Single-threaded dispatcher for publishing SSE events so snapshots reach
            // the browser in the order they were produced. Without this, rapid status
            // updates (PENDING -> STARTED -> COMPLETED) can be reordered across IO
            // threads and the frontend's snapshot merge applies the older state last,
            // producing visible flicker. Long-running side effects (deviceStream.start)
            // launch on the unconstrained scope so they don't head-of-line block events.
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            val eventDispatcher = Dispatchers.IO.limitedParallelism(1)
            val events = SseBroadcaster(mapper)
            val deviceStates = SseBroadcaster(mapper)
            val deviceStream = DeviceStream(onStateChange = { deviceStates.publish(it) })

            suspend fun ApplicationCall.respondJson(value: Any, status: HttpStatusCode = HttpStatusCode.OK) {
                respondText(mapper.writeValueAsString(value), ContentType.Application.Json, status)
            }

            suspend fun deviceStreamTargets(): List<DeviceStreamTarget> =
                withContext(Dispatchers.IO) {
                    engine.call("devices").getValue("devices").jsonArray
                        .mapNotNull { device ->
                            device as JsonObject
                            if ((device["connected"] as? JsonPrimitive)?.booleanOrNull != true) return@mapNotNull null
                            val platform = device.string("platform") ?: return@mapNotNull null
                            val type = StreamDeviceType.forDevice(platform, device.string("type")) ?: return@mapNotNull null
                            DeviceStreamTarget(
                                platform = platform,
                                deviceType = type,
                                deviceId = device.string("device_id") ?: return@mapNotNull null,
                            )
                        }
                }

            // What a run is doing, as the engine tells it: the flow's commands and their state, and the taps,
            // swipes and text sent to the device. The page is told in its own terms. A device being connected
            // to is what this server acts on itself: it starts showing that device's screen.
            // Each engine numbers its requests itself, so each has its own rows. The page's numbering is shared.
            val commandIds = AtomicInteger()
            val registrations = (listOf(engine) + alsoShown).map { shown ->
                val viewerEvents = ViewerEvents(commandIds)
                shown.onEvent { event ->
                    viewerEvents.forPage(event)?.let { json ->
                        scope.launch(eventDispatcher) {
                            events.publishJson(json)
                        }
                    }
                    if (event.name == "connected") {
                        val platform = event.data.string("platform")
                        val deviceType = StreamDeviceType.forDevice(platform, event.data.string("type"))
                        val deviceId = event.data.string("device_id")
                        if (platform != null && deviceType != null && deviceId != null) {
                            scope.launch {
                                deviceStream.start(platform, deviceType, deviceId)
                            }
                        }
                    }
                }
            }
            val eventRegistration = AutoCloseable { registrations.forEach { it.close() } }

            val server = embeddedServer(
                port = resolvedPort,
                factory = Netty,
                configure = { shutdownTimeout = 0; shutdownGracePeriod = 0 },
                host = "127.0.0.1",
            ) {
                intercept(ApplicationCallPipeline.Plugins) {
                    // 127.0.0.1 isn't a security boundary against the browser: a page the user
                    // visits can `fetch("http://127.0.0.1:port/api/...", { mode: "no-cors" })` and
                    // silently drive the simulator. Browsers always set Sec-Fetch-Site on
                    // browser-originated requests, so reject anything that isn't same-origin/none.
                    // A missing header means a non-browser client (curl, scripts) — those aren't
                    // in the CSRF threat model.
                    if (call.request.path().startsWith("/api/") &&
                        call.request.headers["Sec-Fetch-Site"] !in ALLOWED_FETCH_SITES) {
                        call.respond(HttpStatusCode.Forbidden)
                        finish()
                    }
                }
                routing {
                    get("/") { call.respondText(readViewerHtml(), ContentType.Text.Html) }
                    get("/api/events/stream") { events.stream(call) }
                    get("/api/device/state") { deviceStates.stream(call, deviceStream.state) }
                    get("/api/device/targets") { call.respondJson(mapOf("devices" to deviceStreamTargets())) }
                    post("/api/device/start") {
                        data class Request(
                            val platform: String? = null,
                            val deviceType: StreamDeviceType? = null,
                            val deviceId: String? = null,
                        )
                        val request = runCatching { mapper.readValue<Request>(call.receiveText()) }.getOrNull()
                        val platform = request?.platform
                        val deviceType = request?.deviceType
                        val deviceId = request?.deviceId
                        if (platform.isNullOrBlank() || deviceType == null || deviceId.isNullOrBlank()) {
                            call.respondJson(mapOf("error" to "platform, deviceType, and deviceId are required"), HttpStatusCode.BadRequest)
                            return@post
                        }
                        call.respondJson(deviceStream.start(platform, deviceType, deviceId))
                    }
                    post("/api/device/input") {
                        // Opaque proxy to simulator-server's stdin: the browser owns the protocol
                        // (`touch Down x,y`, `key Down code`, ...). Reject newlines so a caller
                        // can't smuggle a second command in one POST.
                        val line = call.receiveText()
                        if (line.isEmpty() || line.length > 256 || line.any { it == '\n' || it == '\r' }) {
                            call.respondJson(mapOf("error" to "invalid input command"), HttpStatusCode.BadRequest)
                            return@post
                        }
                        if (!deviceStream.sendInput(line)) {
                            call.respondJson(mapOf("error" to "no active device stream"), HttpStatusCode.Conflict)
                            return@post
                        }
                        call.respondJson(mapOf("ok" to true))
                    }
                }
            }.start(wait = false)

            System.err.println("mcp_viewer_ready http://127.0.0.1:$resolvedPort")

            return McpViewerServer(
                port = resolvedPort,
                server = server,
                scope = scope,
                deviceStream = deviceStream,
                eventRegistration = eventRegistration,
            )
        }
    }
}

private class DeviceStream(
    private val onStateChange: suspend (DeviceStreamState) -> Unit,
) : AutoCloseable {
    // Two locks so input doesn't block behind a 30s `start()`. Process cleanup is best-effort
    // — the shutdown hook below catches anything that escapes a start/close race.
    private val startLock = Mutex()
    private val inputLock = Mutex()

    @Volatile private var process: Process? = null
    @Volatile private var stdinWriter: OutputStreamWriter? = null

    @Volatile
    var state: DeviceStreamState = DeviceStreamState(status = "idle")
        private set

    init {
        Runtime.getRuntime().addShutdownHook(Thread { process?.destroyForcibly() })
    }

    suspend fun start(platform: String, deviceType: StreamDeviceType, deviceId: String): DeviceStreamState = startLock.withLock {
        val current = state
        if (current.platform == platform && current.deviceId == deviceId &&
            (current.status == "starting" || current.status == "streaming")) {
            return current
        }

        cleanupProcess()
        setState(DeviceStreamState(status = "starting", platform = platform, deviceId = deviceId))

        runCatching {
            SimulatorServer.install()
            val p = ProcessBuilder(
                SimulatorServer.binary().absolutePath,
                deviceType.wire, "--id", deviceId,
            ).redirectErrorStream(false).start()
            process = p
            stdinWriter = OutputStreamWriter(p.outputStream)
            // Drain stderr so the child's pipe never fills, and surface its output for debugging.
            Thread({
                runCatching { BufferedReader(InputStreamReader(p.errorStream)).forEachLine { System.err.println("[simulator-server] $it") } }
            }, "mcp-viewer-simulator-stderr").apply { isDaemon = true }.start()
            val streamUrl = awaitStreamReady(p)
            setState(DeviceStreamState(
                status = "streaming",
                platform = platform,
                deviceId = deviceId,
                streamUrl = streamUrl,
            ))
        }.onFailure { error ->
            cleanupProcess()
            setState(DeviceStreamState(
                status = "error",
                platform = platform,
                deviceId = deviceId,
                message = error.message ?: error.toString(),
            ))
        }

        state
    }

    suspend fun sendInput(line: String): Boolean = inputLock.withLock {
        val writer = stdinWriter ?: return false
        try {
            writer.write(line)
            writer.write("\n")
            writer.flush()
            true
        } catch (e: Throwable) {
            System.err.println("[mcp-viewer] failed to write input to simulator-server: ${e.message}")
            false
        }
    }

    override fun close() = cleanupProcess()

    private fun cleanupProcess() {
        runCatching { stdinWriter?.close() }
        stdinWriter = null
        val p = process ?: return
        p.destroy()
        if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroyForcibly()
        process = null
    }

    private suspend fun setState(next: DeviceStreamState) {
        state = next
        onStateChange(next)
    }

    private fun awaitStreamReady(process: Process): String {
        val reader = BufferedReader(InputStreamReader(process.inputStream))
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            val line = reader.readLine() ?: error("simulator-server exited before announcing stream_ready")
            System.err.println("[simulator-server] $line")
            if (line.startsWith("stream_ready ")) {
                // Drain the rest in the background so the child's stdout pipe doesn't block.
                Thread({ runCatching { reader.forEachLine { System.err.println("[simulator-server] $it") } } },
                    "mcp-viewer-simulator-stdout").apply { isDaemon = true }.start()
                return line.removePrefix("stream_ready ").trim()
            }
        }
        error("simulator-server did not announce stream_ready within 30s")
    }
}

private class SseBroadcaster(private val mapper: ObjectMapper) {
    private val clients = CopyOnWriteArrayList<SseClient>()

    suspend fun publish(value: Any) = publishJson(mapper.writeValueAsString(value))

    suspend fun publishJson(json: String) {
        val message = "data: $json\n\n"
        clients.toList().forEach { client ->
            try {
                client.write(message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                RuntimeException("Error writing SSE message", e).also { e.printStackTrace() }
                clients.remove(client)
            }
        }
    }

    suspend fun stream(call: ApplicationCall, initialValue: Any? = null) {
        call.respondBytesWriter(contentType = ContentType.Text.EventStream) {
            val client = SseClient(this)
            clients.add(client)
            try {
                // Flush headers immediately with an SSE comment. Ktor 2.3.x buffers the
                // response until the first write, so a stream with no initial payload
                // (e.g. /api/events/stream before any event fires) looks like an empty
                // response to the browser and EventSource errors out with ERR_EMPTY_RESPONSE.
                client.write(": ready\n\n")
                if (initialValue != null) {
                    client.write("data: ${mapper.writeValueAsString(initialValue)}\n\n")
                }
                awaitCancellation()
            } finally {
                clients.remove(client)
            }
        }
    }
}

private class SseClient(private val channel: ByteWriteChannel) {
    private val mutex = Mutex()

    suspend fun write(message: String) {
        mutex.withLock {
            channel.writeStringUtf8(message)
            channel.flush()
        }
    }
}
