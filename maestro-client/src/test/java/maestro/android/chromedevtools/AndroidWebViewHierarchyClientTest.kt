package maestro.android.chromedevtools

import com.google.common.truth.Truth.assertThat
import maestro.TreeNode
import maestro.UiElement.Companion.toUiElementOrNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class AndroidWebViewHierarchyClientTest {

    // Simulates a dead WebView devtools endpoint: the fetch never returns.
    private class HangingDevToolsClient : ChromeDevToolsClient {
        val started = CountDownLatch(1)
        override fun getWebViewTreeNodes(ownerPackages: Set<String>): List<TreeNode> {
            started.countDown()
            Thread.sleep(Long.MAX_VALUE)
            return emptyList()
        }
        override fun close() {}
    }

    @Test
    fun augmentHierarchy_whenWebViewFetchHangs_degradesToBaseWithinTimeout() {
        // Base hierarchy contains a WebView node, so augmentation is attempted.
        val base = TreeNode(
            children = listOf(
                TreeNode(attributes = mutableMapOf("class" to "android.webkit.WebView"))
            )
        )
        val hanging = HangingDevToolsClient()
        val client = AndroidWebViewHierarchyClient(hanging, timeout = Duration.ofSeconds(1))

        // Unbounded, this blocks forever; the preemptive assert turns that into a failure.
        lateinit var result: TreeNode
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            result = client.augmentHierarchy(base, chromeDevToolsEnabled = true)
        }

        assertThat(hanging.started.count).isEqualTo(0L) // the fetch was actually attempted
        assertThat(result).isEqualTo(base)              // …then degraded to base on timeout
    }

    @Test
    fun augmentHierarchy_passesTheWebViewOwnersToTheFetch() {
        // The owners are what keeps another app's devtools socket out of the capture.
        var received: Set<String>? = null
        val client = AndroidWebViewHierarchyClient(object : ChromeDevToolsClient {
            override fun getWebViewTreeNodes(ownerPackages: Set<String>): List<TreeNode> {
                received = ownerPackages
                return emptyList()
            }
            override fun close() {}
        })
        val base = TreeNode(
            children = listOf(TreeNode(attributes = mutableMapOf("class" to "android.webkit.WebView")))
        )

        client.augmentHierarchy(base, chromeDevToolsEnabled = true, webViewPackages = { setOf("com.example.app") })

        assertThat(received).containsExactly("com.example.app")
    }

    @Test
    fun augmentHierarchy_looksUpTheWebViewOwnersOnlyWhenItCaptures() {
        // Finding the owners walks the whole hierarchy XML; without devtools mode or a WebView on screen
        // that walk would be wasted on every fetch.
        var lookups = 0
        val owners = { lookups++; setOf("com.example.app") }
        val client = AndroidWebViewHierarchyClient(object : ChromeDevToolsClient {
            override fun getWebViewTreeNodes(ownerPackages: Set<String>): List<TreeNode> = emptyList()
            override fun close() {}
        })
        val withWebView = TreeNode(
            children = listOf(TreeNode(attributes = mutableMapOf("class" to "android.webkit.WebView")))
        )
        val withoutWebView = TreeNode(children = listOf(TreeNode(attributes = mutableMapOf("class" to "android.widget.TextView"))))

        client.augmentHierarchy(withWebView, chromeDevToolsEnabled = false, webViewPackages = owners)
        client.augmentHierarchy(withoutWebView, chromeDevToolsEnabled = true, webViewPackages = owners)
        assertThat(lookups).isEqualTo(0)

        client.augmentHierarchy(withWebView, chromeDevToolsEnabled = true, webViewPackages = owners)
        assertThat(lookups).isEqualTo(1)
    }

    @Test
    fun augmentHierarchy_propagatesFetchFailures() {
        // A real device death must propagate (→ INFRA_ERROR + retry), not degrade to base.
        val boom = IllegalStateException("device server died")
        val client = AndroidWebViewHierarchyClient(object : ChromeDevToolsClient {
            override fun getWebViewTreeNodes(ownerPackages: Set<String>): List<TreeNode> = throw boom
            override fun close() {}
        })
        val base = TreeNode(
            children = listOf(TreeNode(attributes = mutableMapOf("class" to "android.webkit.WebView")))
        )

        val thrown = assertThrows<IllegalStateException> {
            client.augmentHierarchy(base, chromeDevToolsEnabled = true)
        }
        assertThat(thrown).isSameInstanceAs(boom)
    }

    @Test
    fun augmentHierarchy_oneWedgedFetchDoesNotBlockLaterFetches() {
        val base = TreeNode(
            children = listOf(TreeNode(attributes = mutableMapOf("class" to "android.webkit.WebView")))
        )
        val calls = AtomicInteger(0)
        val client = AndroidWebViewHierarchyClient(
            object : ChromeDevToolsClient {
                override fun getWebViewTreeNodes(ownerPackages: Set<String>): List<TreeNode> {
                    // First fetch wedges and IGNORES interruption, like the real dadb socket read —
                    // cancel(true) can't free its thread. Later fetches return immediately.
                    if (calls.getAndIncrement() == 0) {
                        val neverReleased = CountDownLatch(1)
                        while (neverReleased.count > 0) {
                            try { neverReleased.await() } catch (e: InterruptedException) { /* swallow */ }
                        }
                    }
                    return emptyList()
                }
                override fun close() {}
            },
            timeout = Duration.ofSeconds(1),
        )

        client.augmentHierarchy(base, chromeDevToolsEnabled = true) // wedges, degrades after ~1s

        // The wedged first fetch must not hold up this one: it runs on its own thread and returns
        // well under the 1s timeout. (With a shared single worker thread this would queue and pay it.)
        assertTimeoutPreemptively(Duration.ofMillis(700)) {
            client.augmentHierarchy(base, chromeDevToolsEnabled = true)
        }
    }

    @Test
    fun close_waitsForInFlightFetchBeforeClosingDevToolsClient() {
        val events = CopyOnWriteArrayList<String>()
        val fetchStarted = CountDownLatch(1)

        val devTools = object : ChromeDevToolsClient {
            override fun getWebViewTreeNodes(ownerPackages: Set<String>): List<TreeNode> {
                fetchStarted.countDown()
                try {
                    Thread.sleep(Long.MAX_VALUE)          // in-flight work, interrupted by shutdownNow()
                } catch (e: InterruptedException) {
                    events.add("fetch-ended")
                }
                return emptyList()
            }
            override fun close() {
                events.add("client-closed")
            }
        }
        val client = AndroidWebViewHierarchyClient(devTools, timeout = Duration.ofSeconds(30))

        // Run a fetch on a background thread so one is genuinely in flight when we close().
        val base = TreeNode(
            children = listOf(TreeNode(attributes = mutableMapOf("class" to "android.webkit.WebView")))
        )
        val fetchThread = Thread { runCatching { client.augmentHierarchy(base, chromeDevToolsEnabled = true) } }
            .apply { isDaemon = true; start() }
        fetchStarted.await()

        client.close()
        fetchThread.join(5_000)

        // close() must let the interrupted fetch unwind before it tears down the OkHttpClient.
        assertThat(events).containsExactly("fetch-ended", "client-closed").inOrder()
    }

    @Test
    fun testMergeHierarchies1() {
        testMergeHierarchies(
            "[1-2,text=foo]",
            "",
            "[1-2,text=foo]"
        )
    }

    @Test
    fun testMergeHierarchies2() {
        testMergeHierarchies(
            "[1-2,text=foo]",
            "[1-2,text=bar]",
            "[1-2,text=foo][1-2,text=bar]"
        )
    }

    @Test
    fun testMergeHierarchies3() {
        testMergeHierarchies(
            "[1-3,text=foo]",
            "[2-4,text=foo]",
            "[1-3,text=foo]"
        )
    }

    @Test
    fun testMergeHierarchies4() {
        testMergeHierarchies(
            "[1-2,text=foobar]",
            "[1-2,text=foo]",
            "[1-2,text=foobar]"
        )
    }

    @Test
    fun testMergeHierarchies5() {
        testMergeHierarchies(
            "[1-3,text=foobar]",
            "[2-4,text=foo]",
            "[1-3,text=foobar]"
        )
    }

    @Test
    fun testMergeHierarchies6() {
        testMergeHierarchies(
            "[1-2,text=foobar]",
            "[2-4,text=foo]",
            "[1-2,text=foobar][2-4,text=foo]"
        )
    }

    @Test
    fun testMergeHierarchies7() {
        testMergeHierarchies(
            "[1-2,text=foo]",
            "[1-2,id=foo]",
            "[1-2,text=foo,id=foo]"
        )
    }

    @Test
    fun testMergeHierarchies8() {
        testMergeHierarchies(
            "[1-2,text=foo][2-3,text=bar]",
            "[2-3,text=foo]",
            "[1-2,text=foo][2-3,text=bar][2-3,text=foo]"
        )
    }

    @Test
    fun testMergeHierarchies9() {
        testMergeHierarchies(
            "[1-2,text=foo,id=bar]",
            "[1-2,text=foo]",
            "[1-2,text=foo,id=bar]"
        )
    }

    @Test
    fun testMergeHierarchies10() {
        testMergeHierarchies(
            "[1-3,text=foobar]",
            "[2-4,text=foo,id=bar]",
            "[1-3,text=foobar,id=bar]"
        )
    }

    @Test
    fun testMergeHierarchies11() {
        testMergeHierarchies(
            "[1-2,text=foo][2-3,text=bar]",
            "[1-2,id=foo][2-3,id=bar]",
            "[1-2,text=foo,id=foo][2-3,text=bar,id=bar]"
        )
    }

    @Test
    fun testMergeHierarchies12() {
        testMergeHierarchies(
            "[1-2,text=foo]",
            "[2-3,text=foo]",
            "[1-2,text=foo][2-3,text=foo]"
        )
    }

    @Test
    fun testMergeHierarchies13() {
        testMergeHierarchies(
            "[1-2,text=foo]",
            "[2-3,text=]",
            "[1-2,text=foo]"
        )
    }

    @Test
    fun testMergeHierarchies14() {
        testMergeHierarchies(
            "[1-2,text=foo,id=][3-4,text=,id=bar]",
            "[1-2,text=foo,id=bar][3-4,text=foo,id=bar]",
            "[1-2,text=foo,id=bar][3-4,text=foo,id=bar]"
        )
    }

    @Test
    fun testMergeHierarchies15() {
        testMergeHierarchies(
            "[1-2,accessibilityText=foo]",
            "[1-2,text=foo,id=bar]",
            "[1-2,accessibilityText=foo,id=bar]"
        )
    }

    @Test
    fun testMergeHierarchies16() {
        testMergeHierarchies(
            "[1-2,hintText=foo]",
            "[1-2,text=foo,id=bar]",
            "[1-2,hintText=foo,id=bar]"
        )
    }

    private fun testMergeHierarchies(
        base: String,
        webview: String,
        expected: String,
    ) {
        val baseHierarchy = stringToHierarchy(base)
        val webviewHierarchy = stringToHierarchy(webview)

        val mergedHierarchy = AndroidWebViewHierarchyClient.mergeHierarchies(baseHierarchy, webviewHierarchy.children)
        assertThat(hierarchyToString(mergedHierarchy)).isEqualTo(expected)
    }

    @Test
    fun stringToHierarchyTest() {
        val hierarchy1 = stringToHierarchy("[0-1]")
        assertThat(hierarchy1.children).hasSize(1)
        assertThat(hierarchy1.children[0]).isEqualTo(TreeNode(
            attributes = mutableMapOf(
                "bounds" to "[0,0][1,100]"
            )
        ))
        assertThat(hierarchyToString(hierarchy1)).isEqualTo("[0-1]")

        val hierarchy2 = stringToHierarchy("[1-2,text=foo]")
        assertThat(hierarchy2.children).containsExactly(TreeNode(
            attributes = mutableMapOf(
                "text" to "foo",
                "bounds" to "[1,0][2,100]"
            )
        )).inOrder()
        assertThat(hierarchyToString(hierarchy2)).isEqualTo("[1-2,text=foo]")

        val hierarchy3 = stringToHierarchy("[1-2,text=foo,id=bar]")
        assertThat(hierarchy3.children).containsExactly(TreeNode(
            attributes = mutableMapOf(
                "text" to "foo",
                "resource-id" to "bar",
                "bounds" to "[1,0][2,100]"
            )
        )).inOrder()
        assertThat(hierarchyToString(hierarchy3)).isEqualTo("[1-2,text=foo,id=bar]")

        val hierarchy4 = stringToHierarchy("[1-2,text=foo,id=bar][2-3,text=baz,id=boo]")
        assertThat(hierarchy4.children).containsExactly(TreeNode(
            attributes = mutableMapOf(
                "text" to "foo",
                "resource-id" to "bar",
                "bounds" to "[1,0][2,100]"
            )
        ), TreeNode(
            attributes = mutableMapOf(
                "text" to "baz",
                "resource-id" to "boo",
                "bounds" to "[2,0][3,100]"
            )
        )).inOrder()
        assertThat(hierarchyToString(hierarchy4)).isEqualTo("[1-2,text=foo,id=bar][2-3,text=baz,id=boo]")

        val hierarchy5 = stringToHierarchy("")
        assertThat(hierarchy5.children).isEmpty()
        assertThat(hierarchyToString(hierarchy5)).isEqualTo("")
    }

    private fun hierarchyToString(hierarchy: TreeNode): String {
        return hierarchy.aggregate().mapNotNull {
            it.toUiElementOrNull()
        }.map {
            assertThat(it.bounds.y).isEqualTo(0)
            assertThat(it.bounds.height).isEqualTo(100)
            val range = it.bounds.x.toString() + "-" + (it.bounds.x + it.bounds.width).toString()
            val attributes = it.treeNode.attributes.entries.filter { it.key != "bounds" }.map { (key, value) ->
                val finalKey = when (key) {
                    "resource-id" -> "id"
                    else -> key
                }
                "$finalKey=$value"
            }
            return@map "[${(listOf(range) + attributes).joinToString(",")}]"
        }.joinToString("")
    }

    private fun stringToHierarchy(hierarchy: String): TreeNode {
        val nodes = hierarchy.split("]")
            .map { it.trim('[', ']') }
            .filter { it.isNotEmpty() }
            .map {
                val parts = it.split(',')
                val (start, end) = parts.first().split('-').map(String::toInt)
                val bounds = "[$start,0][$end,100]"
                val attributes = parts.drop(1).map {
                    val (key, value) = it.split("=")
                    val finalKey = when (key) {
                        "id" -> "resource-id"
                        else -> key
                    }
                    finalKey to value
                }.toMap() + mapOf("bounds" to bounds)
                TreeNode(attributes.toMutableMap())
            }
        return TreeNode(children = nodes)
    }
}