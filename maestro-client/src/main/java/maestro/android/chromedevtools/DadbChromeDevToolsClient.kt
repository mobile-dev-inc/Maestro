package maestro.android.chromedevtools

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.core.StreamReadConstraints
import com.fasterxml.jackson.core.exc.StreamConstraintsException
import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES
import com.fasterxml.jackson.databind.type.TypeFactory
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import maestro.DeviceConnectionException
import maestro.Maestro
import maestro.MaestroException
import maestro.TreeNode
import maestro.android.AdbSocketFactory
import maestro.android.AndroidDeviceConnection
import maestro.android.boundedAdbCall
import maestro.android.newAdbIoExecutor
import maestro.utils.HttpClient
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.use
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.system.measureTimeMillis

private data class RuntimeResponse<T>(
    val result: RemoteObject<T>
)

// `value` is absent when the in-page expression threw: CDP returns an error object (subtype "error",
// a `description` carrying the JS stack). Nullable so that frame parses instead of raising a parse error.
private data class RemoteObject<T>(
    val type: String,
    val value: T? = null,
    val subtype: String? = null,
    val description: String? = null,
)

data class WebViewInfo(
    val socketName: String,
    val webSocketDebuggerUrl: String,
    val visible: Boolean,
    val attached: Boolean,
    val empty: Boolean,
    val screenX: Int,
    val screenY: Int,
    val width: Int,
    val height: Int,
)

private data class WebViewResponse(
    val description: String,
    val webSocketDebuggerUrl: String,
)

private data class WebViewDescription(
    val visible: Boolean,
    val attached: Boolean,
    val empty: Boolean,
    val screenX: Int,
    val screenY: Int,
    val width: Int,
    val height: Int,
)

// A WebView devtools socket's process: its name (cmdline) and the uid it runs as, when readable.
private data class OwnerProcess(val name: String, val uid: Int?)

private data class DevToolsResponse<T>(
    val id: Int,
    val result: T,
)

// `getByAddress(hostname, bytes)` preserves the hostname through OkHttp's
// `InetSocketAddress`, so `AdbSocketFactory` opens `localabstract:<webview-socket>`
// instead of `localabstract:localhost` (which `getLoopbackAddress()` would yield).
internal class DummyDns : Dns {
    override fun lookup(hostname: String) = listOf(
        java.net.InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1))
    )
}

class DadbChromeDevToolsClient internal constructor(
    private val connection: AndroidDeviceConnection,
    // Test seams; production uses the defaults via the public constructor. [stepTimeoutMillis]
    // bounds each devtools step (the per-webview websocket wait and the discovery shell call);
    // [httpReadTimeoutMillis] overrides the okhttp read timeout that bounds the /json listing
    // reads (null keeps HttpClient.build's default).
    private val stepTimeoutMillis: Long,
    httpReadTimeoutMillis: Long?,
    // Monotonic milliseconds, for retrying a failed package uid lookup later; a seam for tests.
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) : ChromeDevToolsClient {

    constructor(connection: AndroidDeviceConnection) : this(
        connection,
        stepTimeoutMillis = DEVTOOLS_STEP_TIMEOUT_MS,
        httpReadTimeoutMillis = null,
    )

    private val json = jacksonObjectMapper().configure(FAIL_ON_UNKNOWN_PROPERTIES, false).apply {
        // Deep external DOMs exceed Jackson's default 1000-level nesting cap; raise it (see
        // the constant) so the trusted maestro-web.js snapshot decodes instead of being rejected.
        factory.setStreamReadConstraints(
            StreamReadConstraints.builder().maxNestingDepth(WEBVIEW_SNAPSHOT_MAX_NESTING_DEPTH).build()
        )
    }

    // Bounded worker pool for every dadb call this client makes (webview sockets and discovery),
    // owned here so a wedged device cannot starve captures on other devices in the process. Shut
    // down in close().
    private val adbIoExecutor = newAdbIoExecutor()

    // Package sets already warned about by socketsOwnedBy, so the warning is not repeated every fetch.
    private val warnedUnownedPackages: MutableSet<Set<String>> = ConcurrentHashMap.newKeySet()

    // pid -> process of the WebView devtools sockets last discovered; see processesOf.
    private val processCache = ConcurrentHashMap<Int, OwnerProcess>()

    // package -> uid (UNKNOWN_UID when pm does not list it) of on-screen WebView owners; see packageAppIds.
    private val packageUidCache = ConcurrentHashMap<String, Int>()

    // package -> when (clockMillis) a failed uid lookup may be tried again; see packageAppIds.
    private val pmRetryAt = ConcurrentHashMap<String, Long>()

    // The device's API level, once read; see pmListsUids.
    @Volatile
    private var apiLevel: Int? = null

    private val okhttp = HttpClient.build("DadbChromeDevToolsClient").newBuilder()
        .socketFactory(AdbSocketFactory.bounded(adbIoExecutor) { host, _ -> connection.open("localabstract:$host") })
        .dns(DummyDns())
        .apply { httpReadTimeoutMillis?.let { readTimeout(it, TimeUnit.MILLISECONDS) } }
        .build()

    private val script = Maestro::class.java.getResourceAsStream("/maestro-web.js")?.let {
        it.bufferedReader().use { br ->
            br.readText()
        }
    } ?: error("Could not read maestro web script")

    override fun close() {
        okhttp.dispatcher.executorService.shutdown()
        okhttp.connectionPool.evictAll()
        okhttp.cache?.close()
        adbIoExecutor.shutdown()
    }

    override fun getWebViewTreeNodes(ownerPackages: Set<String>): List<TreeNode> {
        return getWebViewInfos(ownerPackages)
            .filter { it.visible }
            .mapNotNull { info ->
                degradeTo(null, "Failed to retrieve WebView hierarchy from chrome devtools: ${info.socketName} ${info.webSocketDebuggerUrl}") {
                    // Stringify in-page: returnByValue over a deep object graph trips V8's depth cap; a string does not.
                    // cycleSafeReplacer drops DOM nodes / cycles so a page whose elements carry framework back-references serializes instead of throwing.
                    val evaluated = evaluateScript<RuntimeResponse<String>>(info.socketName, info.webSocketDebuggerUrl, "$script; maestro.viewportX = ${info.screenX}; maestro.viewportY = ${info.screenY}; maestro.viewportWidth = ${info.width}; maestro.viewportHeight = ${info.height}; JSON.stringify(window.maestro.getContentDescription(), window.maestro.cycleSafeReplacer());").result
                    // No string value means the evaluation itself threw: the page's content defeated serialization,
                    // so classify it as a content failure, not a retryable parse error.
                    val snapshotJson = evaluated.value
                        ?: throw MaestroException.WebViewInspectionFailure(
                            WEBVIEW_SNAPSHOT_SERIALIZATION_FAILED + (evaluated.description?.let { " ($it)" } ?: "")
                        )
                    decodeSnapshot(snapshotJson)
                }
            }
    }

    // A DOM too large or too deeply nested to read is the page's own content -> MaestroException
    // (TEST_ERROR): a read-constraint trip, or the recursive TreeNode bind overflowing the stack before
    // the parser cap trips (small thread stacks reach this under the cap). Other parse failures fail
    // loudly as INFRA_ERROR; a null decode (empty content) returns null so the caller skips the WebView.
    private fun decodeSnapshot(snapshotJson: String): TreeNode? =
        try {
            json.readValue(snapshotJson)
        } catch (e: StackOverflowError) {
            // Constant message only — building a string here could re-overflow the just-exhausted stack.
            throw MaestroException.WebViewInspectionFailure(WEBVIEW_TOO_COMPLEX_MESSAGE, e)
        } catch (e: JsonProcessingException) {
            if (e.isCausedByReadConstraint()) throw MaestroException.WebViewInspectionFailure(WEBVIEW_TOO_COMPLEX_MESSAGE, e)
            throw IllegalStateException("Failed to parse DOM snapshot: $snapshotJson", e)
        }

    // We raised only the nesting cap, but StreamConstraintsException also covers size limits
    // (maxStringLength etc.) — all are the page's own content. It surfaces wrapped in a JsonMappingException
    // during databind, so match the whole cause chain.
    private fun Throwable.isCausedByReadConstraint(): Boolean =
        generateSequence(this as Throwable?) { it.cause }.any { it is StreamConstraintsException }

    // Degrade policy for every step of a webview capture. A transport wedge is a benign per-step skip
    // and degrades to [fallback]: a timed-out websocket wait (TimeoutException) or a dead / timed-out
    // / adbd-refused adb socket (IOException). Everything else fails loudly rather than yield a
    // native-only hierarchy, which surfaces only as untappable-element flake. Handled explicitly ahead
    // of the IOException branch: DeviceConnectionException (a dead device must abort, not degrade) and
    // InterruptedException (re-assert the flag and let cancellation land).
    private inline fun <T> degradeTo(fallback: T, message: String, block: () -> T): T =
        try {
            block()
        } catch (e: DeviceConnectionException) {
            throw e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (e: TimeoutException) {
            logger.warn(message, e)
            fallback
        } catch (e: IOException) {
            // A cancelled read parked in okhttp surfaces here as an InterruptedIOException with the
            // flag set; propagate it so the capture stops. A socket-timeout wedge is the same type but
            // leaves the flag clear, so it still degrades.
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt()
                throw e
            }
            logger.warn(message, e)
            fallback
        }

    inline fun <reified T> evaluateScript(socketName: String, webSocketDebuggerUrl: String, script: String) = makeRequest<T>(
        socketName = socketName,
        webSocketDebuggerUrl = webSocketDebuggerUrl,
        method = "Runtime.evaluate",
        params = mapOf(
            "expression" to script,
            "returnByValue" to true,
        ),
    )

    inline fun <reified T> makeRequest(socketName: String, webSocketDebuggerUrl: String, method: String, params: Any?): T {
        val resultTypeReference = object : TypeReference<T>() {}
        return makeRequest(resultTypeReference, socketName, webSocketDebuggerUrl, method, params)
    }

    fun <T> makeRequest(resultTypeReference: TypeReference<T>, socketName: String, webSocketDebuggerUrl: String, method: String, params: Any?): T {
        val request = json.writeValueAsString(mapOf("id" to 1, "method" to method, "params" to params))
        val url = webSocketDebuggerUrl.replace("ws", "http").toHttpUrl().newBuilder()
            .host(socketName)
            .build()
        val response = makeSingleWebsocketRequest(url, request)
        return try {
            val resultType = TypeFactory.defaultInstance().constructType(resultTypeReference)
            val responseType = TypeFactory.defaultInstance()
                .constructParametricType(DevToolsResponse::class.java, resultType)
            json.readValue<DevToolsResponse<T>>(response, responseType).result
        } catch (e: JsonProcessingException) {
            // A read-constraint trip is the page's own content -> TEST_ERROR (as in decodeSnapshot). A CDP
            // error/event frame is ambiguous without id-matching, so it stays retryable INFRA_ERROR. Both
            // fail loudly so degradeTo won't swallow them.
            if (e.isCausedByReadConstraint()) throw MaestroException.WebViewInspectionFailure(WEBVIEW_TOO_COMPLEX_MESSAGE, e)
            throw IllegalStateException("Failed to parse DOM snapshot from $method on $socketName: $response", e)
        }
    }

    fun getWebViewInfos(ownerPackages: Set<String> = emptySet()): List<WebViewInfo> {
        val socketNames = degradeTo(emptySet(), "Failed to discover WebView devtools sockets. Skipping WebView capture.") {
            discoverWebViewSockets(ownerPackages)
        }
        return socketNames.flatMap { socketName ->
            degradeTo(emptyList(), "Failed to list WebViews on $socketName. Skipping this socket.") {
                getWebViewInfos(socketName)
            }
        }
    }

    fun makeSingleWebsocketRequest(url: HttpUrl, message: String): String {
        val future = CompletableFuture<String>()
        val ws = okhttp.newWebSocket(
            Request.Builder()
                .url(url)
                // The URL host is the socket name, which only selects the adb socket. Without this the
                // upgrade carries `Host: webview_devtools_remote_<pid>`, which WebView 148+ rejects (500).
                .header("Host", DEVTOOLS_HOST_HEADER)
                .build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    future.complete(text)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    future.completeExceptionally(t)
                }
            }
        )
        ws.send(message)
        try {
            return try {
                future.get(stepTimeoutMillis, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                throw TimeoutException("Timed out waiting for websocket response")
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        } finally {
            // close(1000) waits on a graceful handshake an unresponsive endpoint never answers,
            // parking the reader worker until the read timeout; cancel() releases it immediately, so
            // it runs on the success path too.
            ws.cancel()
        }
    }

    private fun getWebViewInfos(socketName: String): List<WebViewInfo> {
        val call = okhttp.newCall(Request.Builder()
            .url("http://$socketName/json")
            .header("Host", DEVTOOLS_HOST_HEADER)
            .build())
        // The client's 10 s read timeout equals the whole augmentation budget, so one socket that never
        // answers (a frozen process that still passed the owner filter) would use all of it and the
        // sockets after it would never be read. A healthy listing answers in milliseconds. Per call, not
        // on the client, which also carries the page websockets and their large DOM snapshots.
        call.timeout().timeout(stepTimeoutMillis, TimeUnit.MILLISECONDS)

        // Throws on failure; the caller's per-socket degradeTo owns the warn-and-skip.
        call.execute().use { response ->
            if (response.code != 200) {
                logger.warn("Request to get WebView infos failed with code ${response.code}. Defaulting to empty list.")
                return emptyList()
            }

            val body = response.body?.string() ?: throw IllegalStateException("No body found")

            return try {
                json.readValue<List<WebViewResponse>>(body).mapNotNull { parsed ->
                    // Description is empty for eg. service workers
                    if (parsed.description.isBlank()) return@mapNotNull null
                    val description = json.readValue(parsed.description, WebViewDescription::class.java)
                    WebViewInfo(
                        socketName = socketName,
                        webSocketDebuggerUrl = parsed.webSocketDebuggerUrl,
                        visible = description.visible,
                        attached = description.attached,
                        empty = description.empty,
                        screenX = description.screenX,
                        screenY = description.screenY,
                        width = description.width,
                        height = description.height,
                    )
                }.filter { it.attached && it.visible && !it.empty }
            } catch (e: JsonProcessingException) {
                throw IllegalStateException("Failed to parse WebView chrome dev tools response:\n$body", e)
            }
        }
    }

    private fun getWebViewSocketNames(): Set<String> {
        // Discovery rides the same wedgeable dadb transport as the webview streams, so
        // it gets the same worker handoff and deadline: without one, a wedged transport parks the
        // capture in an un-abortable shell read before any webview socket is even opened.
        val response = boundedAdbCall(adbIoExecutor, stepTimeoutMillis, "WebView socket discovery") {
            connection.shell("cat /proc/net/unix")
        }
        if (response.exitCode != 0) {
            throw IllegalStateException("Failed get WebView socket names. Command 'cat /proc/net/unix' failed: ${response.allOutput}")
        }
        return response.allOutput.trim().lines().mapNotNull { line ->
            line.split(Regex("\\s+")).lastOrNull()?.takeIf { it.startsWith(WEB_VIEW_SOCKET_PREFIX) }?.substring(1)
        }.toSet()
    }

    // The devtools sockets to query: all of them when [ownerPackages] is empty (owners unknown),
    // otherwise only those owned by one of the packages.
    internal fun discoverWebViewSockets(ownerPackages: Set<String>): Set<String> {
        val discovered = getWebViewSocketNames()
        // No sockets means no live pid is cached any more; see processesOf.
        if (discovered.isEmpty()) processCache.clear()
        if (ownerPackages.isEmpty() || discovered.isEmpty()) return discovered
        return socketsOwnedBy(discovered, ownerPackages)
    }

    // Every app with a debuggable WebView listens on `webview_devtools_remote_<pid>`, including apps in
    // the background. Querying one whose process the cached-app freezer has stopped never answers, and
    // the sockets are queried in turn, so that one socket uses up the whole augmentation budget and the
    // app under test's WebView is never read. Each socket also costs an adb stream OPEN, the operation
    // that intermittently wedges the transport on API 36 (#3419). So keep only the sockets owned by a
    // package whose WebView is on screen.
    //
    // A socket is owned when its process runs under the package's uid, whatever the process is called
    // (`android:process="org.example.webworker"` included). Comparing app ids (uid % 100000) also covers
    // the package in a work profile. Processes sharing the uid through sharedUserId match too, which only
    // costs their sockets. Where the package's uid is unknown (`pm` lacks `-U` before Android 8, or the
    // lookup timed out), the process name decides instead: the package itself (`com.example`), its
    // private processes (`com.example:web`) or global processes named under it (`com.example.web`).
    //
    // Where the owner cannot be determined at all, the socket is kept, as before this filter: a socket
    // name without a pid suffix, or every socket when the lookup resolves no process at all (an
    // unreadable /proc, say). A socket whose process alone is missing while others resolve has exited,
    // and is dropped; it could not have answered.
    private fun socketsOwnedBy(socketNames: Set<String>, packages: Set<String>): Set<String> {
        val pidBySocket = socketNames.mapNotNull { name ->
            name.removePrefix(WEB_VIEW_SOCKET_NAME_PREFIX).toIntOrNull()?.let { name to it }
        }.toMap()
        val unattributable = socketNames - pidBySocket.keys
        val processes = try {
            processesOf(pidBySocket.values.toSet())
        } catch (e: SocketTimeoutException) {
            // boundedAdbCall's deadline. Ownership is unknown, so query every socket, as when nothing
            // resolves; each costs at most the /json deadline. A dead device or an interrupt propagates.
            logger.debug("WebView socket owner lookup timed out; querying every WebView devtools socket", e)
            return socketNames
        }
        if (pidBySocket.isNotEmpty() && processes.isEmpty()) {
            logger.debug("Could not resolve the processes behind {}; querying every WebView devtools socket", socketNames)
            return socketNames
        }
        val ownerAppIds = packageAppIds(packages)
        val owned = pidBySocket.filterValues { pid ->
            val process = processes[pid] ?: return@filterValues false
            val uidMatches = process.uid != null && appIdOf(process.uid) in ownerAppIds
            uidMatches || packages.any { process.name == it || process.name.startsWith("$it:") || process.name.startsWith("$it.") }
        }.keys + unattributable
        if (owned.isEmpty()) {
            // A WebView of these packages is on screen, yet none of its processes has a devtools socket:
            // its WebView is not debuggable, or (with no uid to go on) its process is named outside the
            // package. Without this line the capture silently falls back to the native hierarchy. Warned
            // once per package set, as hierarchy fetches repeat many times a second.
            if (warnedUnownedPackages.add(packages)) {
                logger.warn(
                    "A WebView of {} is on screen, but no devtools socket belongs to that package; its content " +
                        "will not be inspected. Package uids: {}. Skipped sockets and their processes: {}",
                    packages,
                    packages.associateWith { packageUidCache[it]?.takeIf { uid -> uid != UNKNOWN_UID } ?: "unknown" },
                    pidBySocket.mapValues { (_, pid) -> processes[pid]?.let { "${it.name} (uid ${it.uid ?: "unknown"})" } ?: "exited" },
                )
            }
        } else if (owned.size < socketNames.size) {
            logger.debug("Skipping WebView devtools sockets not owned by {}: {}", packages, socketNames - owned)
        }
        return owned
    }

    // Package -> app id for those of [packages] whose uid is known. Each package is looked up once per
    // client: a uid is fixed until the app is uninstalled, and survives updates and clearing its data.
    // A package a working `pm` does not list is remembered as unknown, so it costs no call on later
    // fetches; so is every package before Android 8, whose `pm` has no `-U`. A lookup that failed (`pm`
    // exited non-zero, as on a just-booted device whose package service is not up yet) or timed out is
    // not remembered: process names decide meanwhile, and it is tried again after PM_RETRY_MILLIS, so a
    // broken `pm` costs one call per package per interval rather than one per fetch.
    private fun packageAppIds(packages: Set<String>): Set<Int> {
        val now = clockMillis()
        // Names come from the device's hierarchy and reach a shell command, so only well-formed ones do.
        val unknown = packages.filter {
            !packageUidCache.containsKey(it) && PACKAGE_NAME.matches(it) && (pmRetryAt[it] ?: Long.MIN_VALUE) <= now
        }
        if (unknown.isNotEmpty()) {
            if (!pmListsUids()) {
                unknown.forEach { packageUidCache[it] = UNKNOWN_UID }
            } else {
                val lookup = try {
                    getPackageUids(unknown)
                } catch (e: SocketTimeoutException) {
                    // boundedAdbCall's deadline. Anything else (a dead device, an interrupt) propagates.
                    logger.debug("Package uid lookup for {} timed out; matching their sockets by process name", unknown, e)
                    null
                }
                unknown.forEach { pkg ->
                    if (lookup == null || pkg in lookup.failed) {
                        pmRetryAt[pkg] = now + PM_RETRY_MILLIS
                    } else {
                        packageUidCache[pkg] = lookup.uids[pkg] ?: UNKNOWN_UID
                        pmRetryAt.remove(pkg)
                    }
                }
            }
        }
        return packages.mapNotNull { packageUidCache[it]?.takeIf { uid -> uid != UNKNOWN_UID }?.let(::appIdOf) }.toSet()
    }

    // `pm list packages -U` exists from Android 8 (API 26). The API level is read once; if it cannot be
    // read, pm is tried anyway and a failure is retried as above.
    private fun pmListsUids(): Boolean {
        val sdk = apiLevel ?: try {
            boundedAdbCall(adbIoExecutor, stepTimeoutMillis, "API level lookup") {
                connection.shell("getprop ro.build.version.sdk")
            }.output.trim().toIntOrNull()?.also { apiLevel = it }
        } catch (e: SocketTimeoutException) {
            null
        }
        return sdk == null || sdk >= PM_UID_MIN_API
    }

    private class PackageUidLookup(val uids: Map<String, Int>, val failed: Set<String>)

    // Package -> uid from `pm list packages -U <name>`, which prints `package:<name> uid:<uid>`. The
    // argument is a substring filter (it also lists `<name>.other`), so only an exact name counts. Each
    // package's exit status is reported separately, as the loop's own is only the last pm's; a package
    // whose pm failed is in [PackageUidLookup.failed], not taken to be missing.
    private fun getPackageUids(packages: List<String>): PackageUidLookup {
        val command = "for p in ${packages.joinToString(" ")}; do pm list packages -U \$p || echo \"$PM_FAILED_MARKER\$p\"; done"
        val response = boundedAdbCall(adbIoExecutor, stepTimeoutMillis, "WebView owner package uid lookup") {
            connection.shell(command)
        }
        val lines = response.output.lines().map { it.trim() }
        val failed = lines.filter { it.startsWith(PM_FAILED_MARKER) }.map { it.removePrefix(PM_FAILED_MARKER) }.toSet()
        val uids = lines.mapNotNull { line ->
            PM_PACKAGE_UID.find(line)?.let { match ->
                val (name, uid) = match.destructured
                uid.toIntOrNull()?.let { name to it }
            }
        }.filter { (name, _) -> name in packages }.toMap()
        return PackageUidLookup(uids, failed)
    }

    // pid -> process for [pids], looking up only pids not already cached, so a screen that keeps the
    // same WebView processes costs no shell call beyond discovery. A pid's name and uid are fixed while
    // its process lives, and its socket goes with it; evicting every pid no longer discovered means a
    // pid the kernel reuses later is looked up afresh. Unresolved pids are not cached.
    private fun processesOf(pids: Set<Int>): Map<Int, OwnerProcess> {
        processCache.keys.retainAll(pids)
        val unknown = pids - processCache.keys
        if (unknown.isNotEmpty()) processCache.putAll(getProcesses(unknown))
        return pids.mapNotNull { pid -> processCache[pid]?.let { pid to it } }.toMap()
    }

    // pid -> process, from the uid owning /proc/<pid> and /proc/<pid>/cmdline (the process name,
    // NUL-terminated). Pids only reach the command as Ints, so nothing from the device is interpolated
    // into it.
    private fun getProcesses(pids: Set<Int>): Map<Int, OwnerProcess> {
        val command = "for p in ${pids.joinToString(" ")}; do " +
            "echo \"$PID_MARKER\$p $UID_MARKER\$(stat -c %u /proc/\$p 2>/dev/null)\"; " +
            "cat /proc/\$p/cmdline 2>/dev/null; echo; done"
        val response = boundedAdbCall(adbIoExecutor, stepTimeoutMillis, "WebView socket owner lookup") {
            connection.shell(command)
        }
        val processes = mutableMapOf<Int, OwnerProcess>()
        var pid: Int? = null
        var uid: Int? = null
        response.output.lines().forEach { line ->
            if (line.startsWith(PID_MARKER)) {
                val fields = line.removePrefix(PID_MARKER).trim()
                pid = fields.substringBefore(' ').toIntOrNull()
                uid = fields.substringAfter(UID_MARKER, "").trim().toIntOrNull()
            } else {
                val name = line.substringBefore('\u0000').trim()
                val owner = pid
                if (owner != null && name.isNotEmpty()) processes.putIfAbsent(owner, OwnerProcess(name, uid))
                pid = null
                uid = null
            }
        }
        return processes
    }

    private fun appIdOf(uid: Int) = uid % PER_USER_UID_RANGE

    companion object {
        private const val WEB_VIEW_SOCKET_PREFIX = "@webview_devtools_remote_"
        private const val WEB_VIEW_SOCKET_NAME_PREFIX = "webview_devtools_remote_"
        private const val PID_MARKER = "pid:"
        private const val UID_MARKER = "uid:"
        private const val UNKNOWN_UID = -1
        private const val PM_FAILED_MARKER = "pm-failed:"
        private const val PM_RETRY_MILLIS = 30_000L
        private const val PM_UID_MIN_API = 26

        // Android's uid = userId * 100000 + appId; the app id is the same in every user and profile.
        private const val PER_USER_UID_RANGE = 100_000

        private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)*")
        private val PM_PACKAGE_UID = Regex("^package:(\\S+) uid:(\\d+)")

        // The DevTools server refuses any request whose Host is not localhost or an IP address (its
        // DNS-rebinding guard): plain HTTP such as /json always, and WebSocket upgrades from WebView 148.
        private const val DEVTOOLS_HOST_HEADER = "localhost:9222"

        // Pre-allocated so the StackOverflowError path builds no strings on the just-exhausted stack.
        private const val WEBVIEW_TOO_COMPLEX_MESSAGE =
            "WebView content could not be inspected: its DOM is too large or too deeply nested for " +
                "Maestro to read. This is a property of the page's own content, not test infrastructure."

        // The in-page JSON.stringify threw (e.g. a circular structure from framework-attached DOM properties).
        private const val WEBVIEW_SNAPSHOT_SERIALIZATION_FAILED =
            "WebView content could not be serialized for inspection: the page's DOM defeated in-page " +
                "serialization. This is a property of the page's own content, not test infrastructure."

        // One bound for every devtools step: the per-webview websocket wait and the
        // `cat /proc/net/unix` discovery shell call. Both answer in milliseconds on a healthy device.
        private const val DEVTOOLS_STEP_TIMEOUT_MS = 5_000L

        // Two JSON levels per DOM node, so 2000 ≈ 1000 nodes deep — past real pages (QuintoAndar ~500).
        // On a large stack the parser trips this cap first; on a small worker thread stack (512KB–1MB)
        // the recursive TreeNode bind can overflow below the cap, so decodeSnapshot also catches
        // StackOverflowError. Either way an over-deep DOM is classified as a WebView-content failure.
        private const val WEBVIEW_SNAPSHOT_MAX_NESTING_DEPTH = 2_000

        private val logger = LoggerFactory.getLogger(Maestro::class.java)
    }
}
