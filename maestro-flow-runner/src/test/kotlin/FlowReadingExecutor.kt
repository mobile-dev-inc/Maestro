package maestro.flowrunner

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowExecutor
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InvalidFlowException
import java.nio.file.Path
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText

/**
 * An executor for the selection tests. It reads just enough of a flow file to select it: the name and the
 * tags in the part above the `---` line. A file with no `---` line does not load. It executes nothing.
 */
class FlowReadingExecutor : FlowExecutor<Nothing?> {

    /** The files read so far, in the order they were read. */
    val read = mutableListOf<Path>()

    override fun readFlow(flowFile: FlowFile): FlowInfo {
        read.add(flowFile.path)
        val text = flowFile.text ?: flowFile.path.readText()
        val separator = text.lines().indexOf("---")
        if (separator < 0) {
            throw InvalidFlowException(listOf(Diagnostic("no_commands", "The flow has no --- line", flowFile.path, 1, null)))
        }
        val config = text.lines().take(separator).joinToString("\n")
        val keys = if (config.isBlank()) emptyMap<Any?, Any?>() else YAML.readValue(config, Map::class.java)
        return flowInfo(
            name = keys["name"] as String? ?: flowFile.path.nameWithoutExtension,
            tags = (keys["tags"] as List<*>?).orEmpty().map { it.toString() },
        )
    }

    override suspend fun execute(flowFile: FlowFile, device: Nothing?, options: FlowOptions, listeners: List<FlowListener>): FlowExecutionResult =
        error("The selection tests execute nothing")

    private companion object {
        val YAML = ObjectMapper(YAMLFactory())
    }
}

/** A flow description with a name and tags, which is all selection reads. */
fun flowInfo(name: String, tags: List<String> = emptyList()) = FlowInfo(
    name = name,
    tags = tags,
    appId = null,
    properties = emptyMap(),
    files = emptyList(),
    warnings = emptyList(),
    onFlowStart = emptyList(),
    commands = emptyList(),
    onFlowComplete = emptyList(),
)
