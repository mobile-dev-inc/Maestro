package maestro.android.chromedevtools

import maestro.TreeNode
import java.io.Closeable

// Reads on-screen WebView DOMs via Chrome DevTools. Seam so the fetch can be faked in tests.
interface ChromeDevToolsClient : Closeable {
    /**
     * [ownerPackages] are the packages whose WebViews are on screen. Only devtools sockets owned by
     * one of their processes are queried, so another app's WebView (a frozen cached app, say) cannot
     * stall the capture. Empty means the owners are unknown, and every socket is queried.
     */
    fun getWebViewTreeNodes(ownerPackages: Set<String> = emptySet()): List<TreeNode>
}
