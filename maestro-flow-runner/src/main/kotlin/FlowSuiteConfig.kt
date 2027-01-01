package maestro.flowrunner

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.readText

/**
 * The suite that is wanted: where the flows are, which tags select them and which of them run first. It is a
 * request, so it holds globs and flow names. They become flow files when [Workspace.loadFlowSuite] applies
 * them to a workspace.
 *
 * It is plain data with defaults, so a client can build one in code with no file. A client that has tags
 * from somewhere else, such as its command line, adds them to the lists here before it loads the suite.
 *
 * @property flows globs for where flows are, relative to each directory flows are taken from. A glob that
 * starts with `!` takes flows out again. The default is the top folder only.
 * @property includeTags when not empty, only flows with at least one of these tags are selected.
 * @property excludeTags flows with any of these tags are not selected.
 * @property executionOrder the flows that run first, or null when no order is asked for.
 * @property file the file this config was read from, or null for one built in code. It is here so that
 * [Workspace.loadFlowSuite] does not take the config file for a flow when it lies among them.
 */
data class FlowSuiteConfig(
    val flows: List<String> = listOf("*"),
    val includeTags: List<String> = emptyList(),
    val excludeTags: List<String> = emptyList(),
    val executionOrder: ExecutionOrder? = null,
    val file: Path? = null,
) {
    companion object {

        /**
         * Reads a config from a workspace config file. It only parses: it takes `flows`, `includeTags`,
         * `excludeTags` and `executionOrder`, and ignores every other key, which belong to whoever reads
         * them. An empty file gives the defaults. The config remembers [path] as its [file].
         *
         * A list may be written as a single value, so `flows: login.yaml` is one glob. In `executionOrder`,
         * a missing `continueOnFailure` is true and one written with no value is false.
         *
         * @throws FlowSuiteLoadException when the file cannot be read, is not valid YAML, or gives one of
         * those four keys a value of the wrong shape. The message names the file.
         */
        fun fromFile(path: Path): FlowSuiteConfig {
            val root = parse(path)
            if (root.isMissingNode || root.isNull) return FlowSuiteConfig(file = path)
            if (!root.isObject) throw invalid(path, "it must hold keys and values, but holds ${describe(root)}")

            val defaults = FlowSuiteConfig()
            return FlowSuiteConfig(
                flows = strings(path, "flows", root.get("flows")) ?: defaults.flows,
                includeTags = strings(path, "includeTags", root.get("includeTags")) ?: defaults.includeTags,
                excludeTags = strings(path, "excludeTags", root.get("excludeTags")) ?: defaults.excludeTags,
                executionOrder = executionOrder(path, root.get("executionOrder")),
                file = path,
            )
        }

        private val YAML = ObjectMapper(YAMLFactory())

        private fun parse(path: Path): JsonNode = try {
            YAML.readTree(path.readText())
        } catch (e: JsonProcessingException) {
            throw FlowSuiteLoadException("The config file ${path.absolutePathString()} is not valid YAML: ${e.originalMessage}", e)
        } catch (e: IOException) {
            throw FlowSuiteLoadException("The config file ${path.absolutePathString()} could not be read: $e", e)
        }

        private fun executionOrder(path: Path, node: JsonNode?): ExecutionOrder? {
            if (node == null || node.isNull) return null
            if (!node.isObject) throw invalid(path, "executionOrder must hold keys and values, but is ${describe(node)}")
            return ExecutionOrder(
                flowsOrder = strings(path, "executionOrder.flowsOrder", node.get("flowsOrder")) ?: emptyList(),
                continueOnFailure = continueOnFailure(path, node.get("continueOnFailure")),
            )
        }

        /** Missing is true. Written with no value is false, because only a written `true` has ever meant "go on". */
        private fun continueOnFailure(path: Path, node: JsonNode?): Boolean = when {
            node == null -> true
            node.isNull -> false
            node.isBoolean -> node.booleanValue()
            node.isTextual && node.textValue() in listOf("true", "false") -> node.textValue().toBoolean()
            else -> throw invalid(path, "executionOrder.continueOnFailure must be true or false, but is ${describe(node)}")
        }

        /** A list of strings, or one value standing for a list of one. Null when the key is missing or has no value. */
        private fun strings(path: Path, key: String, node: JsonNode?): List<String>? = when {
            node == null || node.isNull -> null
            node.isValueNode -> listOf(node.asText())
            node.isArray && node.all { it.isValueNode && !it.isNull } -> node.map { it.asText() }
            else -> throw invalid(path, "$key must be a list of strings, but is ${describe(node)}")
        }

        private fun describe(node: JsonNode): String = when {
            node.isObject -> "keys and values"
            node.isArray -> "a list"
            else -> "`${node.asText()}`"
        }

        private fun invalid(path: Path, problem: String) =
            FlowSuiteLoadException("The config file ${path.absolutePathString()} cannot be used: $problem")
    }
}

/**
 * The flows that run first, one after the other, by flow name. The rest of the suite follows.
 *
 * @property flowsOrder the names of the flows, in the order they run.
 * @property continueOnFailure applies to these flows only. False means that when one does not pass, the
 * rest of them do not run.
 */
data class ExecutionOrder(val flowsOrder: List<String>, val continueOnFailure: Boolean = true)
