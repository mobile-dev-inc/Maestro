package maestro.cli.mcp.viewer

import maestro.flowexecutor.contract.CommandInfo
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shows the viewer the commands of each flow that is executed, and how each one ends. It publishes a full
 * [ViewerEvent.FlowState] every time something changes.
 *
 * A flow's hooks are not shown, and neither is a step whose command is not written in the flow's commands.
 *
 * @param flowInfo what the executor reads of the flow with the given id, or null when it does not load.
 * @param sourceOf the text of a file a command is written in, or null when it cannot be read.
 * @param publish where the snapshots go.
 */
internal class McpViewerFlowListener(
    private val flowInfo: (flowId: String) -> FlowInfo?,
    private val sourceOf: (Path) -> String?,
    private val publish: (ViewerEvent) -> Unit = McpViewerEvents::publish,
) : FlowListener {

    // Every command of the flow being executed, top-level and nested, in the order written. It is emptied
    // when a flow starts. The viewer keeps the rows of earlier flows, because a row's id is never used twice.
    private val entries = LinkedHashMap<String, ViewerEvent.CommandEntry>()

    // The row of each command of the flow being executed, by the command's id in that flow.
    private val rowIds = HashMap<String, String>()

    // The command of each step that has started and not finished.
    private val commandIdOfStep = HashMap<Int, String>()

    private val lines = HashMap<Path, List<String>?>()

    override suspend fun onFlowStarted(event: FlowStarted) {
        entries.clear()
        rowIds.clear()
        commandIdOfStep.clear()
        lines.clear()
        // Every command gets a pending row before any of them starts.
        flowInfo(event.flowId)?.commands?.forEach { seed(it, depth = 0) }
        publishSnapshot()
    }

    override suspend fun onStepStarted(event: StepStarted) {
        commandIdOfStep[event.stepId] = event.commandId
        update(event.commandId, CommandStatus.STARTED)
    }

    override suspend fun onStepFinished(event: StepFinished) {
        val commandId = commandIdOfStep.remove(event.stepId) ?: return
        when (val outcome = event.outcome) {
            StepOutcome.Passed -> update(commandId, CommandStatus.COMPLETED)
            // An optional command that did not find its target is an expected miss to the person watching,
            // so it is shown as skipped and not as a warning.
            is StepOutcome.Warned, is StepOutcome.Skipped -> update(commandId, CommandStatus.SKIPPED)
            is StepOutcome.Failed -> {
                update(commandId, CommandStatus.FAILED, outcome.failure.message)
                // The rows still pending are closed, so none is left unresolved when the flow stops here.
                // A command that does start after this, inside a retry for one, gets its status then.
                entries.replaceAll { _, entry ->
                    if (entry.status == CommandStatus.PENDING) entry.copy(status = CommandStatus.SKIPPED) else entry
                }
                publishSnapshot()
            }
        }
    }

    private fun seed(command: CommandInfo, depth: Int) {
        val rowId = nextRowId.incrementAndGet().toString()
        rowIds[command.id] = rowId
        entries[rowId] = ViewerEvent.CommandEntry(
            commandId = rowId,
            yaml = yamlOf(command),
            depth = depth,
            status = CommandStatus.PENDING,
        )
        (command.subcommands + command.subflow?.commands.orEmpty()).forEach { seed(it, depth + 1) }
    }

    /**
     * The command as written, without the `- ` that starts its list item. A command is only known by the
     * lines it is written on, so a command that shares its first line with another one shows that whole line.
     */
    private fun yamlOf(command: CommandInfo): String {
        val fileLines = lines.getOrPut(command.file) { sourceOf(command.file)?.lines() }
            ?: return command.description
        val written = fileLines.subList(
            (command.startLine - 1).coerceIn(0, fileLines.size),
            command.endLine.coerceIn(command.startLine - 1, fileLines.size),
        )
        if (written.isEmpty()) return command.description
        val first = written.first().trimStart().removePrefix("-").trimStart()
        return (listOf(first) + written.drop(1)).joinToString("\n").trimEnd()
    }

    private fun update(commandId: String, status: CommandStatus, errorMessage: String? = null) {
        val rowId = rowIds[commandId] ?: return
        val existing = entries[rowId] ?: return
        entries[rowId] = existing.copy(status = status, errorMessage = errorMessage)
        publishSnapshot()
    }

    private fun publishSnapshot() {
        publish(ViewerEvent.FlowState(entries.values.toList()))
    }

    private companion object {
        // One counter for the whole process, so a row's id only grows from one run to the next. The viewer
        // sorts rows by id, which puts a new run's commands after the ones it already shows.
        val nextRowId = AtomicInteger()
    }
}
