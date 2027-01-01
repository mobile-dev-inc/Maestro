package maestro.flowrunner

import com.fasterxml.jackson.annotation.JsonAnySetter
import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import com.fasterxml.jackson.module.kotlin.KotlinModule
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
    /**
     * This config with a caller's tags added, such as the ones given on a command line. The caller's tags go
     * in front of the config's, which is the order the "tags did not match" error lists them in. Everything
     * else is kept, [file] included.
     */
    fun withCallerTags(includeTags: List<String>, excludeTags: List<String>): FlowSuiteConfig =
        copy(includeTags = includeTags + this.includeTags, excludeTags = excludeTags + this.excludeTags)

    companion object {

        /**
         * Reads a config from a workspace config file. It only parses: it takes `flows`, `includeTags`,
         * `excludeTags` and `executionOrder`, and ignores every other top-level key, which belong to whoever
         * reads them. An empty file gives the defaults. A file that holds only comments is an error. The config remembers [path] as its [file].
         *
         * The four keys are bound the way `WorkspaceExecutionPlanner`'s reader binds them, so a file means
         * here what it means there:
         *
         * - A list may be written as one string, so `flows: login.yaml` is one glob. An empty item of a
         *   list is read as the string `null`.
         * - In `executionOrder`, a missing `continueOnFailure` is true. One written with no value, or with
         *   an empty one, is false, because only a value that reads as true has ever meant "go on".
         * - A key inside `executionOrder` other than its two is an error.
         *
         * @throws FlowSuiteLoadException when the file cannot be read, is not valid YAML, or gives one of
         * those four keys a value of the wrong shape. The message names the file.
         */
        fun fromFile(path: Path): FlowSuiteConfig {
            val text = read(path)
            val inFile = (if (text.isBlank()) null else bind(path, text)) ?: return FlowSuiteConfig(file = path)

            val defaults = FlowSuiteConfig()
            return FlowSuiteConfig(
                flows = inFile.flows?.let(::strings) ?: defaults.flows,
                includeTags = inFile.includeTags?.let(::strings) ?: defaults.includeTags,
                excludeTags = inFile.excludeTags?.let(::strings) ?: defaults.excludeTags,
                executionOrder = inFile.executionOrder?.let {
                    ExecutionOrder(flowsOrder = strings(it.flowsOrder), continueOnFailure = it.continueOnFailure == true)
                },
                file = path,
            )
        }

        /** The same mapper the planner's reader binds a workspace config with: YAML, and the Kotlin module. */
        private val YAML = ObjectMapper(YAMLFactory()).registerModule(KotlinModule.Builder().build())

        private fun read(path: Path): String = try {
            path.readText()
        } catch (e: IOException) {
            throw FlowSuiteLoadException("The config file ${path.absolutePathString()} could not be read: $e", e)
        }

        /** The first document of the file, or null when that document is written as null. */
        private fun bind(path: Path, text: String): ConfigInFile? = try {
            YAML.createParser(text).use { it.readValueAs(ConfigInFile::class.java) }
        } catch (e: JsonProcessingException) {
            throw FlowSuiteLoadException("The config file ${path.absolutePathString()} cannot be used: ${e.originalMessage}", e)
        }

        /** The binding leaves a null where a list has an empty item. It is kept as the string `null`, which is how it has always printed. */
        private fun strings(list: List<String?>): List<String> = list.map { it ?: "null" }
    }
}

/**
 * The part of a workspace config file the runner reads. Its types are the ones `WorkspaceConfig` in
 * `maestro-orchestra-models` gives the same four keys, so the same YAML binds the same way. Every other
 * top-level key is taken and dropped, whatever its value.
 */
private data class ConfigInFile(
    val flows: StringList? = null,
    val includeTags: StringList? = null,
    val excludeTags: StringList? = null,
    val executionOrder: ExecutionOrderInFile? = null,
) {
    @JsonAnySetter
    @Suppress("unused", "UnusedParameter", "EmptyFunctionBlock")
    fun setOtherKey(key: String, value: Any?) {
    }
}

private data class ExecutionOrderInFile(
    val continueOnFailure: Boolean? = true,
    val flowsOrder: List<String?> = emptyList(),
)

/** A list of strings that may be written as one string. */
private class StringList : ArrayList<String?>() {
    companion object {
        @Suppress("unused")
        @JvmStatic
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        fun parse(string: String): StringList = StringList().apply { add(string) }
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
