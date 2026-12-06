package maestro.android.chromedevtools

import maestro.Bounds
import maestro.TreeNode
import maestro.UiElement
import maestro.UiElement.Companion.toUiElementOrNull
import maestro.android.AndroidDeviceConnection
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class AndroidWebViewHierarchyClient(
    private val devToolsClient: ChromeDevToolsClient,
    private val timeout: Duration = DEFAULT_WEBVIEW_AUGMENT_TIMEOUT,
): Closeable {

    constructor(connection: AndroidDeviceConnection) : this(DadbChromeDevToolsClient(connection))

    // Per-fetch daemon threads: cancel(true) can't interrupt the blocking dadb read, so a wedged
    // fetch keeps its own thread rather than blocking later fetches; idle threads are reaped in 60s.
    private val augmentExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "webview-hierarchy-augment").apply { isDaemon = true }
    }

    // [webViewPackages]: the packages owning the on-screen WebViews (see ChromeDevToolsClient). A
    // supplier, so finding them costs nothing unless a WebView capture actually runs.
    fun augmentHierarchy(
        baseHierarchy: TreeNode,
        chromeDevToolsEnabled: Boolean,
        webViewPackages: () -> Set<String> = { emptySet() },
    ): TreeNode {
        if (!chromeDevToolsEnabled) return baseHierarchy
        if (!hasWebView(baseHierarchy)) return baseHierarchy
        // TODO: Adapt to handle chrome in the same way
        val webViewHierarchy = fetchWebViewNodes(webViewPackages()) ?: return baseHierarchy
        val merged = mergeHierarchies(baseHierarchy, webViewHierarchy)
        return merged
    }

    // Null on timeout → caller falls back to the native hierarchy. Real fetch failures propagate.
    private fun fetchWebViewNodes(webViewPackages: Set<String>): List<TreeNode>? {
        val future = augmentExecutor.submit(Callable { devToolsClient.getWebViewTreeNodes(webViewPackages) })
        return try {
            future.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            logger.warn("WebView hierarchy augmentation timed out after {}; using native hierarchy only", timeout)
            null
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    override fun close() {
        augmentExecutor.shutdownNow()
        // Give an in-flight fetch a moment to unwind before closing the OkHttpClient it may be using.
        augmentExecutor.awaitTermination(CLOSE_GRACE_SECONDS, TimeUnit.SECONDS)
        devToolsClient.close()
    }

    companion object {

        private val logger = LoggerFactory.getLogger(AndroidWebViewHierarchyClient::class.java)

        // Caps how long a stalled WebView devtools endpoint can block a command (MA-4119).
        val DEFAULT_WEBVIEW_AUGMENT_TIMEOUT: Duration = Duration.ofSeconds(10)

        // Best-effort grace for an interrupted fetch to stop before close() tears down OkHttp.
        private const val CLOSE_GRACE_SECONDS = 2L

        fun mergeHierarchies(baseHierarchy: TreeNode, webViewHierarchy: List<TreeNode>): TreeNode {
            if (webViewHierarchy.isEmpty()) return baseHierarchy
            val newNodes = mutableListOf<TreeNode>()
            val baseNodes = baseHierarchy.aggregate().mapNotNull { it.toUiElementOrNull() }
            // We can use a quadtree here if this is too slow
            val webViewNodes = webViewHierarchy.flatMap { it.aggregate() }.filter {
                it.attributes["text"]?.isNotBlank() == true
                        || it.attributes["resource-id"]?.isNotBlank() == true
                        || it.attributes["hintText"]?.isNotBlank() == true
                        || it.attributes["accessibilityText"]?.isNotBlank() == true
            }.mapNotNull { it.toUiElementOrNull() }.filter {
                it.bounds.width > 0 && it.bounds.height > 0
            }
            webViewNodes.forEach { webViewNode ->
                if (!baseNodes.any { webViewNode.mergeWith(it) }) {
                    newNodes.add(webViewNode.treeNode)
                }
            }
            if (newNodes.isEmpty()) return baseHierarchy
            return TreeNode(children = listOf(baseHierarchy) + newNodes)
        }

        private fun UiElement.mergeWith(base: UiElement): Boolean {
            if (!this.bounds.intersects(base.bounds)) return false
            val thisTexts = this.treeNode.texts()
            val baseTexts = base.treeNode.texts()
            val thisId = this.treeNode.attributes["resource-id"]
            val baseId = base.treeNode.attributes["resource-id"]

            // web view text is a substring of base text
            val mergeableText = thisTexts.any { baseTexts.any { baseText -> baseText.contains(it) } }

            // web view id matches base id
            val mergeableId = thisId?.isNotEmpty() == true && baseId?.isNotEmpty() == true && thisId == baseId

            // web view id matches base text
            val mergeableId2 = baseTexts.any { it == thisId }

            if (!mergeableText && !mergeableId && !mergeableId2) return false

            val newAttributes = this.treeNode.attributes

            newAttributes.remove("bounds")
            if (baseTexts.isNotEmpty()) {
                newAttributes.remove("text")
                newAttributes.remove("hintText")
                newAttributes.remove("accessibilityText")
            }
            if (baseId?.isNotEmpty() == true) newAttributes.remove("resource-id")

            newAttributes.entries.removeIf { it.value.isEmpty() }

            base.treeNode.attributes += newAttributes

            return true
        }

        private fun TreeNode.texts(): List<String> {
            return listOfNotNull(attributes["text"], attributes["hintText"], attributes["accessibilityText"]).filter { it.isNotEmpty() }
        }

        private fun Bounds.intersects(other: Bounds): Boolean {
            return this.x < other.x + other.width && this.x + this.width > other.x && this.y < other.y + other.height && this.y + this.height > other.y
        }

        private fun hasWebView(node: TreeNode): Boolean {
            if (isWebView(node)) return true
            for (child in node.children) {
                if (hasWebView(child)) return true
            }
            return false
        }

        private fun isWebView(node: TreeNode): Boolean {
            return node.attributes["class"] == WEBVIEW_CLASS_NAME
        }

        const val WEBVIEW_CLASS_NAME = "android.webkit.WebView"
    }
}