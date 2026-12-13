package maestro.cli.engineapi

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import maestro.TreeNode
import maestro.cli.mcp.tools.ViewHierarchyFormatters
import maestro.cli.view.yellow
import maestro.utils.CliInsights
import maestro.utils.Insight
import maestro.utils.chunkStringByWordCount

/**
 * `hierarchy`: the screen of a device, as text. Which text is this engine's own. The `format` among the
 * `options` chooses it:
 *
 * - none: compact JSON for an agent to read, which says what its keys stand for.
 * - `tree`: the whole tree as JSON, which is what `maestro hierarchy` prints.
 * - `csv`: a line for each element, which is what `maestro hierarchy --compact` prints.
 *
 * With `tree` and `csv` there is a person at a terminal, and what Maestro has to say of the screen as it
 * reads it goes to stderr.
 *
 * `android_webview_hierarchy`, when it is there, says how the web views of an Android app are read:
 * `devtools` is through the dev tools of Chrome.
 */
internal object HierarchyMethod {

    fun hierarchy(sessions: DeviceSessions, deviceId: String, options: JsonObject): JsonObject {
        val format = options.string("format")
        if (format != null && format != "tree" && format != "csv") {
            throw EngineApiError("No such format for a hierarchy: $format")
        }
        val text = sessions.withSession(deviceId, options) { session ->
            options.string("android_webview_hierarchy")?.let { how ->
                runBlocking { session.maestro.setAndroidChromeDevToolsEnabled(how == "devtools") }
            }
            when (format) {
                null -> ViewHierarchyFormatters.extractCompactJsonOutput(runBlocking { session.maestro.viewHierarchy() }.root, session.platform)
                "tree" -> tree(sayingInsights { runBlocking { session.maestro.viewHierarchy() }.root })
                else -> csv(sayingInsights { runBlocking { session.maestro.viewHierarchy() }.root })
            }
        }
        return buildJsonObject { put("hierarchy", text) }
    }

    /** Runs [block], and prints what Maestro notices meanwhile to stderr. */
    private fun <T> sayingInsights(block: () -> T): T {
        val say: (Insight) -> Unit = {
            if (it.level != Insight.Level.NONE) {
                val message = StringBuilder()
                val level = it.level.toString().lowercase().replaceFirstChar(Char::uppercase)
                message.append(level.yellow() + ": ")
                it.message.chunkStringByWordCount(12).forEach { chunkedMessage ->
                    message.append("$chunkedMessage ")
                }
                System.err.println(message.toString())
            }
        }
        CliInsights.onInsightsUpdated(say)
        try {
            return block()
        } finally {
            CliInsights.unregisterListener(say)
        }
    }

    internal fun tree(root: TreeNode?): String =
        jacksonObjectMapper()
            .setSerializationInclusion(JsonInclude.Include.NON_NULL)
            .writerWithDefaultPrettyPrinter()
            .writeValueAsString(root)

    internal fun csv(root: TreeNode?): String {
        val nodeToId = mutableMapOf<TreeNode, Int>()
        val csv = StringBuilder()
        var counter = 0
        root?.aggregate()?.forEach { node ->
            nodeToId[node] = counter++
        }
        processTreeToCSV(root, 0, null, nodeToId, csv)
        return "element_num,depth,attributes,parent_num\n$csv"
    }

    private fun processTreeToCSV(
        node: TreeNode?,
        depth: Int,
        parentId: Int?,
        nodeToId: Map<TreeNode, Int>,
        csv: StringBuilder
    ) {
        if (node == null) return

        val nodeId = nodeToId[node] ?: return

        val attributesList = mutableListOf<String>()

        node.attributes.forEach { (key, value) ->
            if (value.isNotEmpty() && value != "false") {
                attributesList.add("$key=$value")
            }
        }

        if (node.clickable == true) attributesList.add("clickable=true")
        if (node.enabled == true) attributesList.add("enabled=true")
        if (node.focused == true) attributesList.add("focused=true")
        if (node.checked == true) attributesList.add("checked=true")
        if (node.selected == true) attributesList.add("selected=true")

        val attributesString = attributesList.joinToString("; ")
        val escapedAttributes = attributesString.replace("\"", "\"\"")

        csv.append("$nodeId,$depth,\"$escapedAttributes\",${parentId ?: ""}\n")

        node.children.forEach { child ->
            processTreeToCSV(child, depth + 1, nodeId, nodeToId, csv)
        }
    }
}
