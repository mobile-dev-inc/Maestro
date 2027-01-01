package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.maestro3.commands.DeviceCommand
import maestro.flowexecutor.maestro3.commands.Flow
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.FlowHeader
import maestro.flowexecutor.maestro3.commands.FlowToRun
import maestro.flowexecutor.maestro3.commands.RepeatCommand
import maestro.flowexecutor.maestro3.commands.RetryCommand
import maestro.flowexecutor.maestro3.commands.RunFlowCommand
import maestro.flowexecutor.maestro3.commands.RunScriptCommand
import maestro.flowexecutor.maestro3.commands.ScriptFile
import maestro.flowexecutor.maestro3.commands.SubflowRef
import maestro.flowexecutor.maestro3.commands.WorkspaceFile
import java.nio.file.Path

/**
 * A flow file on the way from the top-level flow to the one being linked.
 *
 * @property path the file's real path, or for unsaved text with no file behind it the path it was given. What
 * the file names is found from here.
 * @property shown the file as a problem names it: as the `runFlow` that reached it writes it.
 */
internal class Reached(val path: Path, val shown: String)

/**
 * The link step of one load. It finds and reads the file each `runFlow` and `runScript` names, through the
 * workspace's files and from the file that names it, and decodes each flow file it reaches. A flow file is
 * read once however many times it is used, and is not copied into the flow that uses it.
 *
 * It does not stop at the first problem: a command whose file has a problem is left out and the ones beside it
 * are still linked.
 *
 * @param decodeFile decodes the text of a flow file that was found inside the workspace.
 */
internal class Linking(private val files: WorkspaceFiles, private val decodeFile: (text: String, file: Resolved.Inside) -> Decoded) {
    private val reported = mutableListOf<Diagnostic>()
    private val linked = LinkedHashMap<Path, Flow>()
    private val unusable = HashSet<Path>()

    /** Every problem found so far, those inside the flow files reached included. */
    val diagnostics: List<Diagnostic> get() = reported.toList()

    /** Every flow file reached so far that has no problem, by its real path. */
    val subflows: Map<Path, Flow> get() = linked.toMap()

    /**
     * [flow] with the file of each `runFlow` and `runScript` in it found and read, and with the files it
     * depends on listed.
     *
     * @param chain the flow files from the top-level flow down to [flow], itself last. A `runFlow` of one of
     * them is a cycle.
     */
    fun flow(flow: Flow, chain: List<Reached>): Flow {
        val within = Within(chain, LinkedHashSet())
        val header = flow.header
        val linkedHeader = FlowHeader(
            appId = header.appId,
            name = header.name,
            tags = header.tags,
            env = header.env,
            onFlowStart = commands(header.onFlowStart, within),
            onFlowComplete = commands(header.onFlowComplete, within),
            file = header.file,
        )
        val body = commands(flow.commands, within)
        return Flow(linkedHeader, body, within.dependsOn.toList(), flow.mentioningFile)
    }

    private fun commands(commands: List<FlowCommand>, within: Within): List<FlowCommand> =
        commands.mapNotNull { command(it, within) }

    private fun command(command: FlowCommand, within: Within): FlowCommand? = when (command) {
        is RunFlowCommand -> when (val toRun = command.flow) {
            is FlowToRun.InFile -> subflow(command, toRun.file, within)?.let { command.copy(flow = FlowToRun.InFile(it)) }
            is FlowToRun.Inline -> command.copy(flow = FlowToRun.Inline(commands(toRun.commands, within)))
        }
        is RepeatCommand -> command.copy(commands = commands(command.commands, within))
        is RetryCommand -> command.copy(commands = commands(command.commands, within))
        is RunScriptCommand -> script(command, within)?.let { command.copy(script = it) }
        is DeviceCommand -> command
    }

    /** The flow file [command] names, by its real path, or null when it or anything it reaches has a problem. */
    private fun subflow(command: RunFlowCommand, named: SubflowRef, within: Within): SubflowRef? {
        val found = found(command, named.written, within) ?: return null
        val path = found.realPath
        val cycle = within.chain.dropWhile { it.path != path }
        if (cycle.isNotEmpty()) {
            val files = (cycle.map { it.shown } + named.written).joinToString(", which executes ") { "`$it`" }
            diagnostic(command, "this `runFlow` makes a cycle: $files")
            return null
        }
        if (path !in linked && path !in unusable) read(found, command, named, within)
        val flow = linked[path] ?: return null
        within.dependsOn.add(WorkspaceFile(path, files.reported(found)))
        within.dependsOn.addAll(flow.files)
        return named.copy(path = path)
    }

    /** Reads, decodes and links the flow file at [found], and keeps it when it has no problem. */
    private fun read(found: Resolved.Inside, command: RunFlowCommand, named: SubflowRef, within: Within) {
        val path = found.realPath
        val before = reported.size
        val text = files.read(found)
        if (text == null) diagnostic(command, "`${named.written}` cannot be read")
        val decoded = text?.let { decodeFile(it, found) }
        reported += decoded?.diagnostics.orEmpty()
        val flow = decoded?.flow?.let { flow(it, within.chain + Reached(path, named.written)) }
        if (flow != null && reported.size == before) linked[path] = flow else unusable.add(path)
    }

    /** The script file [command] names, read, or null when it has a problem. */
    private fun script(command: RunScriptCommand, within: Within): ScriptFile? {
        val named = command.script
        val found = found(command, named.written, within) ?: return null
        val text = files.read(found)
        if (text == null) {
            diagnostic(command, "`${named.written}` cannot be read")
            return null
        }
        within.dependsOn.add(WorkspaceFile(found.realPath, files.reported(found)))
        return named.copy(path = found.realPath, source = text, mentioningFile = files.mentioningFile(found.realPath))
    }

    /** The file [command] names as [written], found from the real file the command is written in. */
    private fun found(command: FlowCommand, written: String, within: Within): Resolved.Inside? =
        when (val found = files.resolve(from = within.chain.last().path, reference = written)) {
            is Resolved.Inside -> found
            Resolved.Outside -> {
                diagnostic(command, "`${command.name}` names `$written`, which is outside the workspace root")
                null
            }
            Resolved.Missing -> {
                diagnostic(command, "`${command.name}` names `$written`, and there is no file there")
                null
            }
        }

    private fun diagnostic(command: FlowCommand, message: String) {
        reported += Diagnostic(FailureCodes.FLOW_INVALID, message, command.at.file, command.at.startLine, null)
    }

    /**
     * Where the commands being linked are.
     *
     * @property chain the flow files from the top-level flow down to the one the commands are in.
     * @property dependsOn every file that flow has been found to depend on.
     */
    private class Within(val chain: List<Reached>, val dependsOn: MutableSet<WorkspaceFile>)
}
