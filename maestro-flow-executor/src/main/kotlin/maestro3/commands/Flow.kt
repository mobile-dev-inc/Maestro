package maestro.flowexecutor.maestro3.commands

import maestro.flowexecutor.contract.Diagnostic
import java.nio.file.Path

/**
 * A flow file after loading: typed and checked, with no `${...}` evaluated yet. It does not change.
 *
 * @property files every file the flow depends on, itself not included.
 * @property mentioningFile the flow file, as what a path written in it is resolved from.
 */
internal class Flow(
    val header: FlowHeader,
    val commands: List<FlowCommand>,
    val files: List<WorkspaceFile>,
    val mentioningFile: MentioningFile,
)

/**
 * What a flow file says before its commands. It is a value on the [Flow] and never a command.
 *
 * @property appId the app the flow tests, or null when the file names none.
 * @property name the flow's name, or null when the file gives none.
 * @property file the flow file.
 */
internal class FlowHeader(
    val appId: Expr<String>?,
    val name: String?,
    val tags: List<String>,
    val env: Map<String, Expr<String>>,
    val onFlowStart: List<FlowCommand>,
    val onFlowComplete: List<FlowCommand>,
    val file: Path,
)

/** What a flow is called: the name its header gives, and else its file's name without the extension. */
internal fun flowName(header: FlowHeader): String = header.name ?: withoutExtension(header.file)

/** The name of [file] without its extension. A file named by its extension alone, `.yaml`, keeps its whole name. */
internal fun withoutExtension(file: Path): String {
    val fileName = file.fileName.toString()
    return fileName.substringBeforeLast('.').ifEmpty { fileName }
}

/**
 * A flow and every flow it reaches through `runFlow`.
 *
 * @property subflows each flow file a `runFlow` names, by its checked real path. A subflow is not copied into
 * the flow that uses it.
 * @property warnings problems that did not stop the flow loading.
 */
internal class LoadedFlow(val flow: Flow, val subflows: Map<Path, Flow>, val warnings: List<Diagnostic>)

/**
 * The flow file a `runFlow` names.
 *
 * The loader makes one in two steps. Decode makes it with [written] only, and until link has found and checked
 * the file, [path] is the flow file the `runFlow` is written in and not the file it names. Only a flow that
 * link has been through is loaded, so nothing outside the loader sees that.
 *
 * @property path in a loaded flow, the checked real path, which is a key of [LoadedFlow.subflows].
 * @property written the path as the flow writes it.
 */
internal data class SubflowRef(val path: Path, val written: String)

/**
 * The script file a `runScript` names, read at load.
 *
 * As with a [SubflowRef], decode makes it with [written] only. Until link has found, checked and read the
 * file, [path] is the flow file the `runScript` is written in and [source] is empty.
 *
 * @property path in a loaded flow, the checked real path.
 * @property written the path as the flow writes it.
 * @property source in a loaded flow, the file's text.
 * @property mentioningFile the script file, as what a path its code writes is resolved from.
 */
internal data class ScriptFile(val path: Path, val written: String, val source: String, val mentioningFile: MentioningFile)

/**
 * A file in the workspace that a flow depends on.
 *
 * @property path its checked real path.
 * @property reported the file as `readFlow` names it: its real place inside the workspace, under the workspace
 * root as the caller gave it.
 */
internal data class WorkspaceFile(val path: Path, val reported: Path)

/**
 * A file of the workspace, as the file that mentions a path: what the path is resolved from. Nothing here can
 * be read from it. The loader's workspace files make one and are the only code that can open one, so a path
 * cannot be resolved anywhere else.
 */
internal interface MentioningFile
