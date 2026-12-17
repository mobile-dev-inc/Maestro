package maestro.android.chromedevtools

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.google.common.net.InetAddresses
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dadb.AdbShellResponse
import dadb.AdbStream
import dadb.AdbStreamOpenException
import dadb.Dadb
import maestro.DeviceConnectionException
import maestro.DeviceUnreachableException
import maestro.MaestroException
import maestro.TreeNode
import maestro.android.AndroidDeviceConnection
import maestro.android.FakeDadb
import maestro.android.InterruptProofLatch
import maestro.android.NeverRespondingStream
import maestro.android.awaitParked
import maestro.android.socketListing
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.Pipe
import okio.buffer
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class DadbChromeDevToolsClientTest {

    // OkHttp builds `InetSocketAddress(InetAddress, port)` from the Dns result;
    // `AdbSocket.connect()` then reads `endpoint.hostString` to build
    // `dadb.open("localabstract:<host>")`, so the webview socket name MUST
    // survive the round-trip through DummyDns.
    @Test
    fun `DummyDns preserves the original hostname through OkHttp's InetSocketAddress`() {
        val hostname = "webview_devtools_remote_25535"

        val resolved = DummyDns().lookup(hostname).single()
        val socketAddr = InetSocketAddress(resolved, 9222)

        assertThat(socketAddr.hostString).isEqualTo(hostname)
    }

    // ── one bad webview devtools socket must not abort the whole capture ──

    @Test
    fun `one unresponsive webview does not abort hierarchy capture`() {
        // The DEAD socket is listed first so its websocket timeout hits before the healthy
        // webview is ever attempted: aborting on it would lose the healthy hierarchy.
        val deadWebSocket = NeverRespondingStream()
        val streams = mapOf(
            "localabstract:webview_devtools_remote_111" to ArrayDeque<() -> AdbStream>(listOf(
                { CannedHttpStream(httpResponse(webViewListing("/devtools/page/1"))) },
                { deadWebSocket },
            )),
            "localabstract:webview_devtools_remote_222" to ArrayDeque<() -> AdbStream>(listOf(
                { CannedHttpStream(httpResponse(webViewListing("/devtools/page/2"))) },
                { WebSocketServerStream(HEALTHY_NODE_RESPONSE) },
            )),
        )
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111", "webview_devtools_remote_222") },
            onOpen = { destination -> streams.getValue(destination).removeFirst()() },
        )

        val nodes = try {
            clientOver(dadb).use { client ->
                assertTimeoutPreemptively<List<TreeNode>>(Duration.ofSeconds(30)) {
                    client.getWebViewTreeNodes()
                }
            }
        } finally {
            deadWebSocket.release()
        }

        assertThat(nodes).containsExactly(TreeNode(attributes = mutableMapOf("text" to "Hello WebView")))
    }

    // ── the devtools server's Host check ──

    @Test
    fun `the page websocket is opened with a localhost Host header, as WebView 148+ requires`() {
        // The URL host is the socket name, used only to pick the adb socket. Sent as the Host header,
        // WebView 148+ refuses the upgrade with a 500 and the WebView is never read.
        val webSocket = WebSocketServerStream(HEALTHY_NODE_RESPONSE)
        val streams = ArrayDeque<() -> AdbStream>(listOf(
            { CannedHttpStream(httpResponse(webViewListing("/devtools/page/1"))) },
            { webSocket },
        ))
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { streams.removeFirst()() },
        )

        val nodes = clientOver(dadb).use { it.getWebViewTreeNodes() }

        assertThat(webSocket.hostHeader).isEqualTo("localhost:9222")
        assertThat(nodes).containsExactly(TreeNode(attributes = mutableMapOf("text" to "Hello WebView")))
    }

    // ── only the on-screen app's sockets are queried ──

    @Test
    fun `a frozen socket of another app does not block the on-screen app's webview`() {
        // Another app's process loaded a WebView and was then frozen in the background: its socket is
        // listed (first) but never answers. Queried in turn, it used up the whole augmentation budget
        // and the on-screen app's WebView was never read.
        val frozen = NeverRespondingStream()
        val opened = mutableListOf<String>()
        val streams = ArrayDeque<() -> AdbStream>(listOf(
            { CannedHttpStream(httpResponse(webViewListing("/devtools/page/2"))) },
            { WebSocketServerStream(HEALTHY_NODE_RESPONSE) },
        ))
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111", "webview_devtools_remote_222"),
                processes = mapOf(111 to "com.other.app", 222 to "com.example.app"),
            ),
            onOpen = { destination ->
                synchronized(opened) { opened += destination }
                if (destination == "localabstract:webview_devtools_remote_111") frozen
                else streams.removeFirst()()
            },
        )

        val nodes = try {
            // A generous step bound, so only skipping the frozen socket can finish in time.
            clientOver(dadb, stepTimeoutMillis = 30_000).use { client ->
                assertTimeoutPreemptively<List<TreeNode>>(Duration.ofSeconds(5)) {
                    client.getWebViewTreeNodes(setOf("com.example.app"))
                }
            }
        } finally {
            frozen.release()
        }

        assertThat(nodes).containsExactly(TreeNode(attributes = mutableMapOf("text" to "Hello WebView")))
        assertThat(opened).doesNotContain("localabstract:webview_devtools_remote_111")
    }

    @Test
    fun `a frozen socket the filter keeps costs only its listing deadline`() {
        // A cached, frozen process of the on-screen package passes the owner filter. Its /json listing
        // never answers; under the client's 10 s read timeout it would use the whole augmentation budget
        // and the package's other WebView would never be read.
        val frozen = NeverRespondingStream()
        val streams = ArrayDeque<() -> AdbStream>(listOf(
            { CannedHttpStream(httpResponse(webViewListing("/devtools/page/2"))) },
            { WebSocketServerStream(HEALTHY_NODE_RESPONSE) },
        ))
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111", "webview_devtools_remote_222"),
                processes = mapOf(111 to "com.example.app:web", 222 to "com.example.app"),
            ),
            onOpen = { destination ->
                if (destination == "localabstract:webview_devtools_remote_111") frozen
                else streams.removeFirst()()
            },
        )

        val nodes = try {
            clientOver(dadb).use { client ->
                assertTimeoutPreemptively<List<TreeNode>>(Duration.ofSeconds(5)) {
                    client.getWebViewTreeNodes(setOf("com.example.app"))
                }
            }
        } finally {
            frozen.release()
        }

        assertThat(nodes).containsExactly(TreeNode(attributes = mutableMapOf("text" to "Hello WebView")))
    }

    @Test
    fun `sockets of other apps are not opened, but every process of the owning package is`() {
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf(
                    "webview_devtools_remote_111", // the app's main process
                    "webview_devtools_remote_222", // one of its private processes
                    "webview_devtools_remote_666", // a global process named under the package
                    "webview_devtools_remote_333", // another app
                    "webview_devtools_remote_444", // a package whose name merely starts the same
                    "webview_devtools_remote_555", // a process that has since exited
                ),
                processes = mapOf(
                    111 to "com.example.app",
                    222 to "com.example.app:web",
                    666 to "com.example.app.web",
                    333 to "com.other.app",
                    444 to "com.example.apptwo",
                ),
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        val sockets = clientOver(dadb).use { client ->
            client.discoverWebViewSockets(setOf("com.example.app"))
        }

        assertThat(sockets).containsExactly(
            "webview_devtools_remote_111",
            "webview_devtools_remote_222",
            "webview_devtools_remote_666",
        )
    }

    @Test
    fun `an on-screen WebView with no socket of its package is warned about once`() {
        // A process named outside its package is not recognised. Its WebView then silently falls back
        // to the native hierarchy, so the miss must be visible in the log, once rather than per fetch.
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111"),
                processes = mapOf(111 to "shared.process"),
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        val warnings = capturingWarnings {
            clientOver(dadb).use { client ->
                repeat(3) { assertThat(client.discoverWebViewSockets(setOf("com.example.app"))).isEmpty() }
            }
        }

        assertThat(warnings).hasSize(1)
        assertThat(warnings.single()).contains("com.example.app")
        assertThat(warnings.single()).contains("shared.process")
    }

    @Test
    fun `skipping other apps' sockets is not warned about`() {
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111", "webview_devtools_remote_222"),
                processes = mapOf(111 to "com.other.app", 222 to "com.example.app"),
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        val warnings = capturingWarnings {
            clientOver(dadb).use { client -> client.discoverWebViewSockets(setOf("com.example.app")) }
        }

        assertThat(warnings).isEmpty()
    }

    @Test
    fun `when no process name can be resolved at all, every socket is kept`() {
        // An unreadable /proc (or a failed lookup) says nothing about ownership. Dropping every socket
        // would switch WebView capture off for the session, so fall back to querying them all.
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111", "webview_devtools_remote_222"),
                processes = emptyMap(),
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        val sockets = clientOver(dadb).use { client -> client.discoverWebViewSockets(setOf("com.example.app")) }

        assertThat(sockets).containsExactly("webview_devtools_remote_111", "webview_devtools_remote_222")
    }

    @Test
    fun `a socket whose name carries no pid is kept, as its owner cannot be told`() {
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111", "webview_devtools_remote_unknown"),
                processes = mapOf(111 to "com.other.app"),
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        val warnings = capturingWarnings {
            val sockets = clientOver(dadb).use { client -> client.discoverWebViewSockets(setOf("com.example.app")) }
            assertThat(sockets).containsExactly("webview_devtools_remote_unknown")
        }

        assertThat(warnings).isEmpty()
    }

    @Test
    fun `process names are looked up once per process, not on every fetch`() {
        // Hierarchy fetches repeat many times a second; a second shell call on each would double the
        // adb traffic for nothing, as a live process keeps its name.
        var sockets = listOf("webview_devtools_remote_111", "webview_devtools_remote_222")
        val lookups = mutableListOf<Set<Int>>()
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = { sockets },
                processes = mapOf(111 to "com.example.app", 222 to "com.other.app", 333 to "com.example.app:web"),
                lookups = lookups,
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        clientOver(dadb).use { client ->
            repeat(3) {
                assertThat(client.discoverWebViewSockets(setOf("com.example.app"))).containsExactly("webview_devtools_remote_111")
            }
            sockets = sockets + "webview_devtools_remote_333"
            assertThat(client.discoverWebViewSockets(setOf("com.example.app")))
                .containsExactly("webview_devtools_remote_111", "webview_devtools_remote_333")
        }

        assertThat(lookups).containsExactly(setOf(111, 222), setOf(333)).inOrder()
    }

    @Test
    fun `a pid that leaves and returns is looked up again`() {
        // The kernel can reuse a pid for an unrelated process; once its socket has gone, a cached name
        // must not outlive it.
        var sockets = listOf("webview_devtools_remote_111")
        val lookups = mutableListOf<Set<Int>>()
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = { sockets },
                processes = mapOf(111 to "com.example.app"),
                lookups = lookups,
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        clientOver(dadb).use { client ->
            client.discoverWebViewSockets(setOf("com.example.app"))
            sockets = emptyList()
            client.discoverWebViewSockets(setOf("com.example.app"))
            sockets = listOf("webview_devtools_remote_111")
            client.discoverWebViewSockets(setOf("com.example.app"))
        }

        assertThat(lookups).containsExactly(setOf(111), setOf(111)).inOrder()
    }

    @Test
    fun `a WebView in a process named outside its package is found by uid`() {
        // The case name matching cannot see: `android:process="org.example.webworker"`. The process
        // runs under its package's uid, so it is still the package's socket; another app's is not.
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111", "webview_devtools_remote_222"),
                processes = mapOf(111 to "org.example.webworker", 222 to "com.other.app"),
                uids = mapOf(111 to 10123, 222 to 10200),
                packageUids = mapOf("com.example.app" to 10123, "com.other.app" to 10200),
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        val warnings = capturingWarnings {
            val sockets = clientOver(dadb).use { client -> client.discoverWebViewSockets(setOf("com.example.app")) }
            assertThat(sockets).containsExactly("webview_devtools_remote_111")
        }

        assertThat(warnings).isEmpty()
    }

    @Test
    fun `a package's process in a work profile is found by its app id`() {
        // uid = userId * 100000 + appId: the same app in user 10 runs as 1010123, while pm reports 10123.
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111"),
                processes = mapOf(111 to "org.example.webworker"),
                uids = mapOf(111 to 1010123),
                packageUids = mapOf("com.example.app" to 10123),
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        val sockets = clientOver(dadb).use { client -> client.discoverWebViewSockets(setOf("com.example.app")) }

        assertThat(sockets).containsExactly("webview_devtools_remote_111")
    }

    @Test
    fun `only pm's exact package line gives a package its uid`() {
        // `pm list packages -U com.example.app` also lists `com.example.app.two`; taking its uid would
        // claim that app's sockets for this package.
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111"),
                processes = mapOf(111 to "org.example.other"),
                uids = mapOf(111 to 10500),
                packageUids = mapOf("com.example.app.two" to 10500),
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        val sockets = clientOver(dadb).use { client -> client.discoverWebViewSockets(setOf("com.example.app")) }

        assertThat(sockets).isEmpty()
    }

    @Test
    fun `each package's uid is looked up once, whether pm lists it or not`() {
        val pmLookups = mutableListOf<List<String>>()
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111"),
                processes = mapOf(111 to "org.example.webworker"),
                uids = mapOf(111 to 10123),
                packageUids = mapOf("com.example.app" to 10123),
                pmLookups = pmLookups,
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        clientOver(dadb).use { client ->
            repeat(3) { client.discoverWebViewSockets(setOf("com.example.app", "com.not.installed")) }
        }

        assertThat(pmLookups).hasSize(1)
        assertThat(pmLookups.single()).containsExactly("com.example.app", "com.not.installed")
    }

    @Test
    fun `a timed-out package uid lookup falls back to process names and is retried later`() {
        // A slow pm must cost only the uid match, not the capture, and must not leave the package marked
        // as having no uid. Retrying on every fetch would spend the lookup's deadline on each one.
        // Counted on arrival: the stalled call stays asleep on an abandoned worker past the test's end.
        val pmCalls = java.util.concurrent.atomic.AtomicInteger()
        val answer = shellWith(
            sockets = listOf("webview_devtools_remote_111", "webview_devtools_remote_222"),
            processes = mapOf(111 to "com.example.app", 222 to "org.example.webworker"),
            uids = mapOf(111 to 10123, 222 to 10123),
            packageUids = mapOf("com.example.app" to 10123),
        )
        val dadb = FakeDadb(
            onShell = { command ->
                if (command.contains("pm list packages") && pmCalls.incrementAndGet() == 1) Thread.sleep(2_000)
                answer(command)
            },
            onOpen = { error("no socket is opened by discovery") },
        )

        var now = 0L
        clientOver(dadb, stepTimeoutMillis = 300, clockMillis = { now }).use { client ->
            assertThat(client.discoverWebViewSockets(setOf("com.example.app"))).containsExactly("webview_devtools_remote_111")
            assertThat(client.discoverWebViewSockets(setOf("com.example.app"))).containsExactly("webview_devtools_remote_111")
            assertThat(pmCalls.get()).isEqualTo(1)

            now += 30_000
            assertThat(client.discoverWebViewSockets(setOf("com.example.app")))
                .containsExactly("webview_devtools_remote_111", "webview_devtools_remote_222")
        }

        assertThat(pmCalls.get()).isEqualTo(2)
    }

    @Test
    fun `a failed pm call is not taken to mean the package has no uid`() {
        // On a just-booted device pm can fail (`cmd: Can't find service: package`). Caching that as "pm
        // does not list it" would switch uid matching off for the session.
        var now = 0L
        val pmFailing = mutableSetOf("com.example.app")
        val pmLookups = mutableListOf<List<String>>()
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111"),
                processes = mapOf(111 to "org.example.webworker"),
                uids = mapOf(111 to 10123),
                packageUids = mapOf("com.example.app" to 10123),
                pmLookups = pmLookups,
                pmFailing = pmFailing,
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        clientOver(dadb, clockMillis = { now }).use { client ->
            assertThat(client.discoverWebViewSockets(setOf("com.example.app"))).isEmpty()
            pmFailing.clear()
            assertThat(client.discoverWebViewSockets(setOf("com.example.app"))).isEmpty()
            assertThat(pmLookups).hasSize(1) // not retried on every fetch

            now += 30_000
            assertThat(client.discoverWebViewSockets(setOf("com.example.app"))).containsExactly("webview_devtools_remote_111")
        }

        assertThat(pmLookups).hasSize(2)
    }

    @Test
    fun `before Android 8 pm is not asked for uids and process names decide`() {
        // pm has no -U before API 26. Asking anyway would fail, and so be retried, for the whole session.
        val pmLookups = mutableListOf<List<String>>()
        val apiLevelReads = java.util.concurrent.atomic.AtomicInteger()
        val answer = shellWith(
            sockets = listOf("webview_devtools_remote_111", "webview_devtools_remote_222"),
            processes = mapOf(111 to "com.example.app", 222 to "org.example.webworker"),
            uids = mapOf(111 to 10123, 222 to 10123),
            packageUids = mapOf("com.example.app" to 10123),
            pmLookups = pmLookups,
            apiLevel = 25,
        )
        val dadb = FakeDadb(
            onShell = { command ->
                if (command.startsWith("getprop")) apiLevelReads.incrementAndGet()
                answer(command)
            },
            onOpen = { error("no socket is opened by discovery") },
        )

        clientOver(dadb).use { client ->
            repeat(3) {
                assertThat(client.discoverWebViewSockets(setOf("com.example.app"))).containsExactly("webview_devtools_remote_111")
            }
        }

        assertThat(pmLookups).isEmpty()
        assertThat(apiLevelReads.get()).isEqualTo(1)
    }

    @Test
    fun `a timed-out owner lookup queries every socket rather than none`() {
        // Ownership is unknown, as when no process resolves; skipping every socket would lose the capture.
        val stallFirstLookup = AtomicBoolean(true)
        val answer = shellWith(
            sockets = listOf("webview_devtools_remote_111", "webview_devtools_remote_222"),
            processes = mapOf(111 to "com.example.app", 222 to "com.other.app"),
        )
        val dadb = FakeDadb(
            onShell = { command ->
                if (command.contains("cmdline") && stallFirstLookup.getAndSet(false)) Thread.sleep(2_000)
                answer(command)
            },
            onOpen = { error("no socket is opened by discovery") },
        )

        val sockets = clientOver(dadb, stepTimeoutMillis = 300).use { client ->
            client.discoverWebViewSockets(setOf("com.example.app"))
        }

        assertThat(sockets).containsExactly("webview_devtools_remote_111", "webview_devtools_remote_222")
    }

    @Test
    fun `a malformed package name never reaches the shell`() {
        // Package names come from the device's hierarchy and are interpolated into the pm command.
        val pmLookups = mutableListOf<List<String>>()
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111"),
                processes = mapOf(111 to "com.example.app"),
                pmLookups = pmLookups,
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        clientOver(dadb).use { client -> client.discoverWebViewSockets(setOf("com.example.app; reboot")) }

        assertThat(pmLookups).isEmpty()
    }

    @Test
    fun `with no known owner every socket is queried, as before`() {
        val dadb = FakeDadb(
            onShell = shellWith(
                sockets = listOf("webview_devtools_remote_111", "webview_devtools_remote_222"),
                processes = emptyMap(),
            ),
            onOpen = { error("no socket is opened by discovery") },
        )

        val sockets = clientOver(dadb).use { client -> client.discoverWebViewSockets(emptySet()) }

        assertThat(sockets).containsExactly("webview_devtools_remote_111", "webview_devtools_remote_222")
    }

    // ── an interrupt is a cancellation, not a bad webview ──

    @Test
    fun `an interrupt while awaiting a websocket response aborts the capture and re-asserts the flag`() {
        // Ordering matters: the interrupt lands on the FIRST webview's websocket wait. Degrading
        // it like an ordinary bad webview would clear the interrupt flag and go on to capture the
        // second webview, so cancellation (a watchdog, the capture-level timeout) never lands.
        val deadWebSocket = NeverRespondingStream()
        val deadWebSocketOpened = CountDownLatch(1)
        val secondWebViewOpened = AtomicBoolean(false)
        val streams = mapOf(
            "localabstract:webview_devtools_remote_111" to ArrayDeque<() -> AdbStream>(listOf(
                { CannedHttpStream(httpResponse(webViewListing("/devtools/page/1"))) },
                { deadWebSocketOpened.countDown(); deadWebSocket },
            )),
            "localabstract:webview_devtools_remote_222" to ArrayDeque<() -> AdbStream>(listOf(
                { CannedHttpStream(httpResponse(webViewListing("/devtools/page/2"))) },
                { secondWebViewOpened.set(true); WebSocketServerStream(HEALTHY_NODE_RESPONSE) },
            )),
        )
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111", "webview_devtools_remote_222") },
            onOpen = { destination -> streams.getValue(destination).removeFirst()() },
        )

        val completedNormally = AtomicBoolean(false)
        val thrown = AtomicReference<Throwable>()
        val flagReasserted = AtomicBoolean(false)
        val done = CountDownLatch(1)
        try {
            // Generous step timeout: the capture must still be parked on the websocket future
            // when the interrupt lands, not already degraded by the bound under test elsewhere.
            clientOver(dadb, stepTimeoutMillis = 5_000).use { client ->
                val capture = Thread {
                    try {
                        client.getWebViewTreeNodes()
                        completedNormally.set(true)
                    } catch (t: Throwable) {
                        thrown.set(t)
                        flagReasserted.set(Thread.currentThread().isInterrupted)
                    } finally {
                        done.countDown()
                    }
                }.apply {
                    isDaemon = true
                    start()
                }

                // Interrupt only once the capture thread is parked on the dead webview's
                // websocket future (its only park after the websocket opens; the HTTP listings
                // completed synchronously before it).
                assertWithMessage("the dead webview's websocket was never opened")
                    .that(deadWebSocketOpened.await(10, TimeUnit.SECONDS)).isTrue()
                awaitParked(capture)
                capture.interrupt()

                assertWithMessage("the capture did not finish within 10s of the interrupt")
                    .that(done.await(10, TimeUnit.SECONDS)).isTrue()
            }
        } finally {
            deadWebSocket.release()
        }

        assertWithMessage("the capture completed normally instead of aborting on the interrupt")
            .that(completedNormally.get()).isFalse()
        assertThat(thrown.get()).isInstanceOf(InterruptedException::class.java)
        assertWithMessage("the interrupt flag was not re-asserted").that(flagReasserted.get()).isTrue()
        assertWithMessage("the capture moved on to the next webview after the interrupt")
            .that(secondWebViewOpened.get()).isFalse()
    }

    @Test
    fun `an interrupt while reading a devtools listing aborts the capture instead of degrading`() {
        // The same cancellation as the websocket-future case, parked one layer down in an okhttp
        // socket read (the /json listing). The interrupt arrives as an InterruptedIOException (an
        // IOException) the transport-wedge degrade would otherwise swallow; the re-asserted flag is
        // what separates it from a socket-timeout wedge.
        val deadListing = NeverRespondingStream()
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { deadListing },
        )

        val thrown = AtomicReference<Throwable>()
        val flagReasserted = AtomicBoolean(false)
        val done = CountDownLatch(1)
        try {
            clientOver(dadb, stepTimeoutMillis = 5_000).use { client ->
                val capture = Thread {
                    try {
                        client.getWebViewInfos()
                    } catch (t: Throwable) {
                        thrown.set(t)
                        flagReasserted.set(Thread.currentThread().isInterrupted)
                    } finally {
                        done.countDown()
                    }
                }.apply {
                    isDaemon = true
                    start()
                }

                // The listing socket opens, the request write completes into the Buffer sink, then the
                // read parks: that read is the only lasting park, so awaitParked lands on it.
                awaitParked(capture)
                capture.interrupt()

                assertWithMessage("the capture did not finish within 10s of the interrupt")
                    .that(done.await(10, TimeUnit.SECONDS)).isTrue()
            }
        } finally {
            deadListing.release()
        }

        assertWithMessage("the interrupt during the listing read was swallowed instead of propagating")
            .that(thrown.get()).isInstanceOf(InterruptedIOException::class.java)
        assertWithMessage("the interrupt flag was not re-asserted").that(flagReasserted.get()).isTrue()
    }

    @Test
    fun `a garbage devtools listing aborts the capture loudly instead of silently degrading`() {
        // Garbage JSON in a 200 response is a real devtools break, not a transport wedge, so it must
        // fail loudly instead of dropping the socket's webviews to untappable "element not found".
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { CannedHttpStream(httpResponse("this is not json")) },
        )

        clientOver(dadb).use { client ->
            assertThrows<IllegalStateException> { client.getWebViewInfos() }
        }
    }

    @Test
    fun `a webview described with a malformed debugger url aborts the capture loudly`() {
        // Same policy at the listing step: a bad CDP payload from a reachable webview (an unparseable
        // webSocketDebuggerUrl) is a real break, not a transport wedge, so it must propagate.
        val badUrlListing =
            """[{"description":"{\"attached\":true,\"empty\":false,\"height\":600,\"screenX\":0,\"screenY\":0,\"visible\":true,\"width\":400}","webSocketDebuggerUrl":"not a valid url"}]"""
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { CannedHttpStream(httpResponse(badUrlListing)) },
        )

        clientOver(dadb).use { client ->
            assertThrows<IllegalArgumentException> { client.getWebViewTreeNodes() }
        }
    }

    @Test
    fun `a malformed Runtime evaluate reply aborts the capture loudly`() {
        // The evaluate-path twin of the garbage-listing case: a reachable webview answering the CDP
        // evaluate with unparseable JSON is a real break, not a transport wedge. makeRequest must not
        // rewrap it to an IOException degradeTo swallows — it has to propagate.
        val streams = ArrayDeque<() -> AdbStream>(listOf(
            { CannedHttpStream(httpResponse(webViewListing("/devtools/page/1"))) },
            { WebSocketServerStream("this is not json") },
        ))
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { streams.removeFirst()() },
        )

        clientOver(dadb).use { client ->
            assertThrows<IllegalStateException> { client.getWebViewTreeNodes() }
        }
    }

    @Test
    fun `a CDP error or event frame stays retryable INFRA, not blamed on the customer`() {
        // Without CDP id-matching the first frame may be an unsolicited event, a protocol/transport
        // error, or a real content error — too ambiguous to call the customer's fault. It stays
        // IllegalStateException (INFRA_ERROR, retryable); only a DOM too deep to parse (decodeSnapshot)
        // is reclassified as a customer-side failure. Revisit if id-matching is added.
        val streams = ArrayDeque<() -> AdbStream>(listOf(
            { CannedHttpStream(httpResponse(webViewListing("/devtools/page/1"))) },
            { WebSocketServerStream("""{"id":1,"error":{"code":-32000,"message":"Object reference chain is too long"}}""") },
        ))
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { streams.removeFirst()() },
        )

        clientOver(dadb).use { client ->
            assertThrows<IllegalStateException> { client.getWebViewTreeNodes() }
        }
    }

    @Test
    fun `a WebView whose DOM defeats in-page JSON serialization is a test-side failure, not infra`() {
        val errorFrame =
            """{"id":1,"result":{"result":{"type":"object","subtype":"error","className":"TypeError","description":"TypeError: Converting circular structure to JSON\n    --> starting at object with constructor 'HTMLInputElement'\n    |     property '__reactFiber${'$'}rf8jxem5jd' -> object with constructor 'oH'\n    --- property 'stateNode' closes the circle","objectId":"1.1.1"},"exceptionDetails":{"exceptionId":1,"text":"Uncaught"}}}"""
        val streams = ArrayDeque<() -> AdbStream>(listOf(
            { CannedHttpStream(httpResponse(webViewListing("/devtools/page/1"))) },
            { WebSocketServerStream(errorFrame) },
        ))
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { streams.removeFirst()() },
        )

        clientOver(dadb).use { client ->
            val thrown = assertThrows<MaestroException> { client.getWebViewTreeNodes() }
            assertThat(thrown.message).contains("could not be serialized")
        }
    }

    @Test
    fun `a WebView response too large for Jackson's read constraints is a test-side failure, not infra`() {
        // A read-constraint trip parsing the CDP response — here a 1001-digit number tripping
        // maxNumberLength, the same StreamConstraintsException class a >20MB DOM string trips on the
        // envelope's value — is the page's own content, so it must surface as MaestroException
        // (TEST_ERROR), not the retried IllegalStateException (INFRA_ERROR).
        val hugeNumber = "9".repeat(1001)
        val streams = ArrayDeque<() -> AdbStream>(listOf(
            { CannedHttpStream(httpResponse(webViewListing("/devtools/page/1"))) },
            { WebSocketServerStream("""{"id":$hugeNumber,"result":{"result":{"type":"string","value":"{}"}}}""") },
        ))
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { streams.removeFirst()() },
        )

        clientOver(dadb).use { client ->
            val thrown = assertThrows<MaestroException> { client.getWebViewTreeNodes() }
            assertThat(thrown.message).contains("too large or too deeply nested")
        }
    }

    @Test
    fun `a DOM too deep for returnByValue is still captured as a serialized snapshot`() {
        // The fake answers -32000 for the object graph and returns the snapshot only when stringified,
        // so the capture succeeds only if it fetches a string.
        val streams = ArrayDeque<() -> AdbStream>(listOf(
            { CannedHttpStream(httpResponse(webViewListing("/devtools/page/1"))) },
            { DeepDomWebSocketStream(snapshotJson = """{"attributes":{"text":"Hello WebView"},"children":[]}""") },
        ))
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { streams.removeFirst()() },
        )

        val nodes = clientOver(dadb).use { client ->
            client.getWebViewTreeNodes()
        }

        assertThat(nodes).containsExactly(TreeNode(attributes = mutableMapOf("text" to "Hello WebView")))
    }

    @Test
    fun `a stringified snapshot preserves nested children and coerces boolean attributes`() {
        // JS booleans (is-loading, selected) must still coerce into the String-valued attribute map and
        // nesting must survive the decode — parity with the old path.
        val snapshot =
            """{"attributes":{"text":"root","is-loading":true},"children":[{"attributes":{"text":"child","selected":false},"children":[]}]}"""
        val streams = ArrayDeque<() -> AdbStream>(listOf(
            { CannedHttpStream(httpResponse(webViewListing("/devtools/page/1"))) },
            { DeepDomWebSocketStream(snapshotJson = snapshot) },
        ))
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { streams.removeFirst()() },
        )

        val root = clientOver(dadb).use { it.getWebViewTreeNodes() }.single()

        assertThat(root.attributes["text"]).isEqualTo("root")
        assertThat(root.attributes["is-loading"]).isEqualTo("true")
        val child = root.children.single()
        assertThat(child.attributes["text"]).isEqualTo("child")
        assertThat(child.attributes["selected"]).isEqualTo("false")
    }

    // A TreeNode JSON nested `depth` levels deep. Two JSON levels per node, so 600 trips Jackson's
    // default 1000-level cap.
    private fun nestedSnapshotJson(depth: Int): String {
        val sb = StringBuilder()
        repeat(depth) { sb.append("""{"attributes":{"text":"n"},"children":[""") }
        sb.append("""{"attributes":{"text":"leaf"},"children":[]}""")
        repeat(depth) { sb.append("]}") }
        return sb.toString()
    }

    private fun captureSnapshot(snapshotJson: String): List<TreeNode> {
        val streams = ArrayDeque<() -> AdbStream>(listOf(
            { CannedHttpStream(httpResponse(webViewListing("/devtools/page/1"))) },
            { DeepDomWebSocketStream(snapshotJson = snapshotJson) },
        ))
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { streams.removeFirst()() },
        )
        return clientOver(dadb).use { it.getWebViewTreeNodes() }
    }

    private fun TreeNode.depth(): Int = 1 + (children.maxOfOrNull { it.depth() } ?: 0)

    @Test
    fun `a DOM that overflows the databind stack under the cap is a test-side failure, not infra`() {
        // On a constrained thread stack the recursive TreeNode bind overflows well before the 2000-level
        // parser cap trips (950 nodes = 1900 levels here). That StackOverflowError must still surface as a
        // MaestroException (TEST_ERROR), not escape as a raw Error the worker treats as INFRA_ERROR.
        val thrown = AtomicReference<Throwable?>()
        val capture = Thread(null, {
            try {
                captureSnapshot(nestedSnapshotJson(950))
            } catch (t: Throwable) {
                thrown.set(t)
            }
        }, "small-stack", 256L * 1024)
        capture.start()
        capture.join()

        // Requested thread-stack size is a hint some JVMs floor upward. If this platform gave enough
        // stack that the bind did not overflow under the cap, the scenario cannot be exercised — skip.
        // Otherwise the overflow (by far the deepest frames, in decodeSnapshot's databind) must be
        // reclassified as a MaestroException, not escape as a raw Error.
        assumeTrue(thrown.get() != null, "constrained stack did not overflow under the cap on this platform")
        assertThat(thrown.get()).isInstanceOf(MaestroException::class.java)
        assertThat(thrown.get()!!.message).contains("too large or too deeply nested")
    }

    @Test
    fun `a WebView DOM deeper than Jackson's default nesting cap is captured, not dropped`() {
        // 600 nodes (1200 JSON levels) is past Jackson's default 1000; the trusted snapshot must still
        // decode rather than drop the whole WebView.
        val nodes = captureSnapshot(nestedSnapshotJson(600))

        assertThat(nodes).hasSize(1)
        assertThat(nodes.single().depth()).isEqualTo(601) // 600 wrappers + leaf
    }

    @Test
    fun `an unparseable DOM snapshot fails the capture loudly instead of degrading to null`() {
        // Invalid JSON is a real fault: it must surface, not be swallowed by degradeTo into a
        // native-only hierarchy.
        assertThrows<IllegalStateException> {
            captureSnapshot("""{"attributes":{"text":"x"},"children":[""") // truncated, never closes
        }
    }

    @Test
    fun `a WebView DOM deeper than the snapshot nesting cap is a test-side failure, not infra`() {
        // Past the 2000-level cap the snapshot trips Jackson's nesting limit while decoding. That depth
        // is WebView content, so it must surface as MaestroException (TEST_ERROR), not IllegalStateException.
        val thrown = assertThrows<MaestroException> { captureSnapshot(nestedSnapshotJson(1100)) }
        assertThat(thrown.message).contains("too large or too deeply nested")
    }

    @Test
    fun `a snapshot that decodes to null skips the WebView instead of failing the run`() {
        // A JSON literal null (an empty/absent content description) is benign: skip this WebView so the
        // run continues on the native hierarchy, rather than hard-failing it as infra.
        assertThat(captureSnapshot("null")).isEmpty()
    }

    @Test
    fun `the websocket is torn down when the response times out`() {
        val stream = NeverRespondingStream()
        val dadb = FakeDadb(onOpen = { stream })

        try {
            clientOver(dadb).use { client ->
                assertThrows<TimeoutException> {
                    client.makeSingleWebsocketRequest(
                        "http://webview_devtools_remote_111/devtools/page/1".toHttpUrl(),
                        "{}",
                    )
                }
                // 2s grace: well before the 10s socket read timeout that would eventually
                // release the connection anyway, so only an explicit cancel can pass this.
                val closed = stream.closed.await(2, TimeUnit.SECONDS)
                assertWithMessage("websocket connection was not torn down after the response timed out")
                    .that(closed).isTrue()
            }
        } finally {
            stream.release()
        }
    }

    @Test
    fun `the websocket is torn down after a successful response`() {
        // The endpoint answers once then goes silent (no EOF), so a graceful close() would park the
        // reader worker until the read timeout. Only an unconditional cancel() tears it down promptly.
        val stream = WebSocketServerStream(HEALTHY_NODE_RESPONSE, keepAliveAfterResponse = true)
        val dadb = FakeDadb(onOpen = { stream })

        clientOver(dadb).use { client ->
            val response = client.makeSingleWebsocketRequest(
                "http://webview_devtools_remote_111/devtools/page/1".toHttpUrl(),
                "{}",
            )
            assertThat(response).isEqualTo(HEALTHY_NODE_RESPONSE)
            val closed = stream.closed.await(2, TimeUnit.SECONDS)
            assertWithMessage("the websocket was not torn down after a successful response")
                .that(closed).isTrue()
        }
    }

    @Test
    fun `a non-200 devtools listing response is closed`() {
        val stream = CannedHttpStream(httpResponse("busy", code = 500))
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { stream },
        )

        clientOver(dadb).use { client ->
            assertThat(client.getWebViewInfos()).isEmpty()
            val closed = stream.closed.await(2, TimeUnit.SECONDS)
            assertWithMessage("the non-200 listing response was not closed").that(closed).isTrue()
        }
    }

    // ── socket discovery rides the same wedgeable dadb transport ──

    @Test
    fun `webview discovery degrades to an empty capture when the shell call hangs forever`() {
        // Discovery one step earlier in the chain: the `cat /proc/net/unix` call blocks in a raw
        // socket read that ignores Thread.interrupt(), so without its own bound the capture hangs.
        val park = InterruptProofLatch()
        val dadb = FakeDadb(
            onShell = {
                park.awaitUninterruptibly()
                error("shell must not complete")
            },
        )

        val nodes = try {
            clientOver(dadb).use { client ->
                assertTimeoutPreemptively<List<TreeNode>>(Duration.ofSeconds(30)) {
                    client.getWebViewTreeNodes()
                }
            }
        } finally {
            park.release()
        }

        assertThat(nodes).isEmpty()
    }

    @Test
    fun `a failed discovery shell command aborts the capture loudly`() {
        // A non-zero `cat /proc/net/unix` exit is a real device/permission failure, not the transport
        // wedge the discovery bound degrades: it propagates so the capture fails visibly instead of
        // silently proceeding with a native-only hierarchy.
        val dadb = FakeDadb(
            onShell = { AdbShellResponse("", "cat: /proc/net/unix: Permission denied", 1) },
        )

        clientOver(dadb).use { client ->
            assertThrows<IllegalStateException> { client.getWebViewInfos() }
        }
    }

    // ── an adb OPEN rejection is a per-stream failure, not a device death ──

    @Test
    fun `a webview socket that rejects the adb OPEN is skipped and the connection stays alive`() {
        // A stale webview_devtools_remote_* socket whose renderer is gone answers the OPEN with a
        // CLSE, which dadb raises as AdbStreamOpenException. The transport that carried that reply
        // is alive by construction, so the capture must skip just that webview and the connection
        // must not be marked dead.
        val healthyStreams = ArrayDeque<() -> AdbStream>(listOf(
            { CannedHttpStream(httpResponse(webViewListing("/devtools/page/2"))) },
            { WebSocketServerStream(HEALTHY_NODE_RESPONSE) },
        ))
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111", "webview_devtools_remote_222") },
            onOpen = { destination ->
                if (destination == "localabstract:webview_devtools_remote_111") {
                    throw AdbStreamOpenException(destination, "adbd refused to open stream: $destination")
                }
                healthyStreams.removeFirst()()
            },
        )
        val connection = AndroidDeviceConnection.forTest(dadb = dadb)

        val nodes = DadbChromeDevToolsClient(connection).use { client ->
            assertTimeoutPreemptively<List<TreeNode>>(Duration.ofSeconds(30)) {
                client.getWebViewTreeNodes()
            }
        }

        assertThat(nodes).containsExactly(TreeNode(attributes = mutableMapOf("text" to "Hello WebView")))
        assertWithMessage("an OPEN rejection of one webview socket marked the whole connection dead")
            .that(connection.isShutdown()).isFalse()
    }

    // ── pinning: degradation must never swallow a dead/unauthorized device ──

    @Test
    fun `a device connection failure on the discovery shell call still propagates`() {
        val dadb = FakeDadb(
            onShell = { throw DeviceUnreachableException("shell: cat /proc/net/unix", RuntimeException("adb transport gone")) },
        )

        clientOver(dadb).use { client ->
            assertThrows<DeviceConnectionException> { client.getWebViewInfos() }
        }
    }

    @Test
    fun `a device connection failure while listing webviews still propagates`() {
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { throw DeviceUnreachableException("open: $it", RuntimeException("adb transport gone")) },
        )

        clientOver(dadb).use { client ->
            assertThrows<DeviceConnectionException> { client.getWebViewInfos() }
        }
    }

    @Test
    fun `a device connection failure on the websocket still propagates`() {
        val streams = ArrayDeque<() -> AdbStream>(listOf(
            { CannedHttpStream(httpResponse(webViewListing("/devtools/page/1"))) },
            { throw DeviceUnreachableException("open: websocket", RuntimeException("adb transport gone")) },
        ))
        val dadb = FakeDadb(
            onShell = { socketListing("webview_devtools_remote_111") },
            onOpen = { streams.removeFirst()() },
        )

        clientOver(dadb).use { client ->
            assertThrows<DeviceConnectionException> { client.getWebViewTreeNodes() }
        }
    }

    // ── fixtures ──

    // WARN-and-above messages the client logs (through the `maestro.Maestro` logger) while [block] runs.
    private fun capturingWarnings(block: () -> Unit): List<String> {
        val messages = java.util.Collections.synchronizedList(mutableListOf<String>())
        val appender = object : org.apache.logging.log4j.core.appender.AbstractAppender(
            "capture-warnings", null, null, true, org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY,
        ) {
            override fun append(event: org.apache.logging.log4j.core.LogEvent) {
                if (event.level.isMoreSpecificThan(org.apache.logging.log4j.Level.WARN)) {
                    messages += event.message.formattedMessage
                }
            }
        }
        val logger = org.apache.logging.log4j.LogManager.getLogger("maestro.Maestro") as org.apache.logging.log4j.core.Logger
        // Without a test config Log4j2 logs at ERROR only, which would drop the warning before the appender.
        val previousLevel = logger.level
        appender.start()
        logger.addAppender(appender)
        logger.level = org.apache.logging.log4j.Level.WARN
        try {
            block()
        } finally {
            logger.level = previousLevel
            logger.removeAppender(appender)
            appender.stop()
        }
        return messages.toList()
    }

    // Answers socket discovery (`cat /proc/net/unix`) with [sockets]; the owner lookup with each pid's
    // uid ([uids], blank when absent) and /proc/<pid>/cmdline, the process name NUL-terminated (pids
    // missing from [processes] read as empty, like a process that has exited); and `pm list packages -U`
    // from [packageUids], with pm's substring matching. Each lookup's pids are appended to [lookups],
    // each package uid lookup's names to [pmLookups].
    private fun shellWith(
        sockets: List<String>,
        processes: Map<Int, String>,
        lookups: MutableList<Set<Int>> = mutableListOf(),
        uids: Map<Int, Int> = emptyMap(),
        packageUids: Map<String, Int> = emptyMap(),
        pmLookups: MutableList<List<String>> = mutableListOf(),
        pmFailing: Set<String> = emptySet(),
        apiLevel: Int = 34,
    ): (String) -> AdbShellResponse = shellWith({ sockets }, processes, lookups, uids, packageUids, pmLookups, pmFailing, apiLevel)

    // As above, with the socket listing re-read on every discovery, so a test can change it between fetches.
    private fun shellWith(
        sockets: () -> List<String>,
        processes: Map<Int, String>,
        lookups: MutableList<Set<Int>>,
        uids: Map<Int, Int> = emptyMap(),
        packageUids: Map<String, Int> = emptyMap(),
        pmLookups: MutableList<List<String>> = mutableListOf(),
        pmFailing: Set<String> = emptySet(),
        apiLevel: Int = 34,
    ): (String) -> AdbShellResponse = { command ->
        val loopArgs = { command.substringAfter("for p in ").substringBefore(";").trim().split(" ") }
        when {
            command.contains("/proc/net/unix") -> socketListing(*sockets().toTypedArray())
            command == "getprop ro.build.version.sdk" -> AdbShellResponse("$apiLevel\n", "", 0)
            command.contains("pm list packages -U") -> {
                val names = loopArgs()
                synchronized(pmLookups) { pmLookups += names }
                // A failing pm (e.g. `cmd: Can't find service: package`) exits non-zero, which the
                // command's `|| echo pm-failed:<name>` turns into a marker line.
                AdbShellResponse(
                    names.joinToString("") { name ->
                        if (name in pmFailing) "pm-failed:$name\n"
                        else packageUids.filterKeys { it.contains(name) }.entries.joinToString("") { (pkg, uid) -> "package:$pkg uid:$uid\n" }
                    },
                    if (names.any { it in pmFailing }) "cmd: Can't find service: package\n" else "",
                    0,
                )
            }
            command.contains("cmdline") -> {
                val pids = loopArgs().map { it.toInt() }
                synchronized(lookups) { lookups += pids.toSet() }
                AdbShellResponse(
                    pids.joinToString("") { pid -> "pid:$pid uid:${uids[pid] ?: ""}\n${processes[pid]?.let { "$it\u0000" } ?: ""}\n" },
                    "",
                    0,
                )
            }
            else -> error("unexpected shell command: $command")
        }
    }


    // The internal constructor shrinks the per-step bound so degrade paths do not wait out the
    // production 5s deadlines; tests parking a caller ON that bound pass a generous one instead.
    private fun clientOver(
        dadb: Dadb,
        stepTimeoutMillis: Long = 500,
        clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    ): DadbChromeDevToolsClient =
        DadbChromeDevToolsClient(
            AndroidDeviceConnection.forTest(dadb = dadb),
            stepTimeoutMillis = stepTimeoutMillis,
            httpReadTimeoutMillis = null,
            clockMillis = clockMillis,
        )

    private fun httpResponse(body: String, code: Int = 200): String {
        val status = if (code == 200) "200 OK" else "$code Server Error"
        return "HTTP/1.1 $status\r\n" +
            "Content-Type: application/json\r\n" +
            "Content-Length: ${body.encodeToByteArray().size}\r\n" +
            "Connection: close\r\n" +
            "\r\n" +
            body
    }

    private fun webViewListing(pagePath: String): String =
        """[{"description":"{\"attached\":true,\"empty\":false,\"height\":600,\"screenX\":0,\"screenY\":0,\"visible\":true,\"width\":400}","webSocketDebuggerUrl":"ws://127.0.0.1$pagePath"}]"""

    // FakeDadb, NeverRespondingStream, InterruptProofLatch, awaitParked, socketListing: see AdbTestFixtures.kt.

    /** An HTTP exchange whose entire response is canned up front; records `close()`. */
    private class CannedHttpStream(response: String) : AdbStream {
        val closed = CountDownLatch(1)
        override val source = Buffer().writeUtf8(response)
        override val sink = Buffer()
        override fun close() {
            closed.countDown()
        }
    }

    /**
     * A minimal websocket server over a fake adb stream: answers the HTTP upgrade handshake,
     * then pushes [responsePayload] as a single unmasked text frame. The client's own frames are
     * absorbed unparsed; only the handshake headers are read (for the key). [close] is recorded in
     * [closed]. When [keepAliveAfterResponse] is set the response stream is left open (no EOF), so a
     * graceful close() would park the reader until the read timeout and only cancel() tears it down.
     *
     * Like the DevTools server in WebView 148+, it refuses an upgrade whose `Host` is neither localhost
     * nor an IP address (see [isSafeDevToolsHost]); the Host it received is kept in [hostHeader].
     */
    private class WebSocketServerStream(
        responsePayload: String,
        keepAliveAfterResponse: Boolean = false,
    ) : AdbStream {
        private val request = Pipe(1024L * 1024)
        private val response = Pipe(1024L * 1024)

        val closed = CountDownLatch(1)

        // The Host header of the upgrade request, once it has been read.
        @Volatile
        var hostHeader: String? = null

        override val source = response.source.buffer()
        override val sink = request.sink.buffer()

        override fun close() {
            closed.countDown()
        }

        init {
            Thread {
                val reader = request.source.buffer()
                val upgrade = readUpgradeRequest(reader)
                hostHeader = upgrade.host
                if (!isSafeDevToolsHost(upgrade.host)) {
                    response.sink.buffer().use { it.writeHostRejected(upgrade.host) }
                    return@Thread
                }
                val key = upgrade.key
                val accept = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray())
                )
                val payload = responsePayload.encodeToByteArray()
                check(payload.size <= 0xFFFF) { "fixture encodes at most 16-bit frame lengths" }
                val out = response.sink.buffer()
                out.writeUtf8("HTTP/1.1 101 Switching Protocols\r\n")
                out.writeUtf8("Upgrade: websocket\r\n")
                out.writeUtf8("Connection: Upgrade\r\n")
                out.writeUtf8("Sec-WebSocket-Accept: $accept\r\n")
                out.writeUtf8("\r\n")
                out.writeByte(0x81) // FIN + text frame
                if (payload.size < 126) {
                    out.writeByte(payload.size)
                } else {
                    out.writeByte(126) // 16-bit extended length follows
                    out.writeShort(payload.size)
                }
                out.write(payload)
                out.flush()
                // Closing the sink signals EOF, letting the client tear the connection down cleanly.
                // keepAliveAfterResponse leaves it open to mimic a wedged endpoint that answered once
                // and then went silent, so only an explicit cancel() releases the reader.
                if (!keepAliveAfterResponse) out.close()
            }.apply {
                isDaemon = true
                start()
            }
        }
    }

    /**
     * A WebView whose DOM is too deep for `returnByValue`. After the WS handshake it reads the client's
     * evaluate frame: if the expression serialized the snapshot with `JSON.stringify` it answers with the
     * string-valued snapshot, otherwise with the `-32000 "Object reference chain is too long"` error a
     * real device returns for the object graph.
     */
    private class DeepDomWebSocketStream(private val snapshotJson: String) : AdbStream {
        private val request = Pipe(1024L * 1024)
        private val response = Pipe(1024L * 1024)

        val closed = CountDownLatch(1)

        override val source = response.source.buffer()
        override val sink = request.sink.buffer()

        override fun close() {
            closed.countDown()
        }

        init {
            Thread {
                val reader = request.source.buffer()
                val upgrade = readUpgradeRequest(reader)
                if (!isSafeDevToolsHost(upgrade.host)) {
                    response.sink.buffer().use { it.writeHostRejected(upgrade.host) }
                    return@Thread
                }
                val key = upgrade.key
                val accept = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray())
                )
                val out = response.sink.buffer()
                out.writeUtf8("HTTP/1.1 101 Switching Protocols\r\n")
                out.writeUtf8("Upgrade: websocket\r\n")
                out.writeUtf8("Connection: Upgrade\r\n")
                out.writeUtf8("Sec-WebSocket-Accept: $accept\r\n")
                out.writeUtf8("\r\n")
                // Flush the handshake first: okhttp only sends the evaluate frame once it sees 101.
                out.flush()

                val evaluateRequest = readClientTextFrame(reader)
                val payload = if (evaluateRequest.contains("JSON.stringify")) {
                    val encoded = jacksonObjectMapper().writeValueAsString(snapshotJson)
                    """{"id":1,"result":{"result":{"type":"string","value":$encoded}}}"""
                } else {
                    """{"id":1,"error":{"code":-32000,"message":"Object reference chain is too long"}}"""
                }
                val bytes = payload.encodeToByteArray()
                check(bytes.size <= 0xFFFF) { "fixture encodes at most 16-bit frame lengths" }
                out.writeByte(0x81) // FIN + text frame
                if (bytes.size < 126) {
                    out.writeByte(bytes.size)
                } else {
                    out.writeByte(126) // 16-bit extended length follows
                    out.writeShort(bytes.size)
                }
                out.write(bytes)
                out.flush()
                out.close()
            }.apply {
                isDaemon = true
                start()
            }
        }

        // Reads one masked client text frame (RFC 6455) and returns its UTF-8 payload.
        private fun readClientTextFrame(reader: BufferedSource): String {
            reader.readByte() // FIN + opcode; the client sends the request as a single text frame
            val second = reader.readByte().toInt() and 0xFF
            val masked = second and 0x80 != 0
            val length = when (val len7 = second and 0x7F) {
                126 -> reader.readShort().toInt() and 0xFFFF
                127 -> reader.readLong().toInt()
                else -> len7
            }
            val mask = if (masked) reader.readByteArray(4) else ByteArray(4)
            val data = reader.readByteArray(length.toLong())
            for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
            return String(data, Charsets.UTF_8)
        }
    }

    private companion object {
        // A healthy reply carries the snapshot as a string-typed RemoteObject (fetched via JSON.stringify).
        const val HEALTHY_NODE_RESPONSE =
            """{"id":1,"result":{"result":{"type":"string","value":"{\"attributes\":{\"text\":\"Hello WebView\"},\"children\":[]}"}}}"""
    }
}

private class UpgradeRequest(val key: String, val host: String?)

// Reads a websocket upgrade request's headers, up to the blank line that ends them.
private fun readUpgradeRequest(reader: BufferedSource): UpgradeRequest {
    var key = ""
    var host: String? = null
    while (true) {
        val line = reader.readUtf8LineStrict()
        if (line.isEmpty()) break
        val value = line.substringAfter(':').trim()
        when {
            line.startsWith("Sec-WebSocket-Key:", ignoreCase = true) -> key = value
            line.startsWith("Host:", ignoreCase = true) -> host = value
        }
    }
    return UpgradeRequest(key, host)
}

// The DevTools server's DNS-rebinding guard (Chromium's RequestIsSafeToServe), applied to websocket
// upgrades from WebView 148: no Host, `localhost`, or an IPv4 / bracketed IPv6 literal, on any port.
// Chromium also accepts `*.localhost` and a few other loopback names; the client never sends those.
private fun isSafeDevToolsHost(host: String?): Boolean {
    if (host == null) return true
    val name = if (host.startsWith("[")) {
        // Bracketed IPv6 literal: "[::1]" or "[::1]:9222".
        host.substringBefore(']').removePrefix("[").takeIf { it.contains(':') } ?: return false
    } else {
        host.substringBefore(':')
    }
    // Strict literal parsing, no DNS: rejects "1..1", "999.1.1.1" and other non-addresses.
    return name == "localhost" || InetAddresses.isInetAddress(name)
}

// The refusal WebView 148+ sends for an unsafe Host: a 500 instead of the 101, and no frames. Also
// says so on stderr, since a test that hits it fails later and less clearly (e.g. "expected nodes
// but was []").
private fun BufferedSink.writeHostRejected(host: String?) {
    System.err.println("Fake DevTools server refused the websocket upgrade: unsafe Host header '$host'")
    val body = "Host header is specified and is not an IP address or localhost."
    writeUtf8("HTTP/1.1 500 Internal Server Error\r\n")
    writeUtf8("Content-Length: ${body.length}\r\n")
    writeUtf8("\r\n")
    writeUtf8(body)
}
