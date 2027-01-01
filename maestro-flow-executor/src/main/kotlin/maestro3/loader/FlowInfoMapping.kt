package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.contract.CommandIds
import maestro.flowexecutor.contract.CommandIds.FlowList
import maestro.flowexecutor.contract.CommandInfo
import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.maestro3.commands.DeviceCommand
import maestro.flowexecutor.maestro3.commands.Flow
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.FlowToRun
import maestro.flowexecutor.maestro3.commands.LoadedFlow
import maestro.flowexecutor.maestro3.commands.RepeatCommand
import maestro.flowexecutor.maestro3.commands.RetryCommand
import maestro.flowexecutor.maestro3.commands.RunFlowCommand
import maestro.flowexecutor.maestro3.commands.RunScriptCommand
import java.nio.file.Path

/**
 * What `readFlow` says about [loaded]: the flow as written, with nothing evaluated. A command's id is where it
 * is, from the top-level flow down, so it is the same each time the same text is read.
 *
 * Not built yet: `appId` is null whatever the flow writes. The loader may not read the header's `appId`, and
 * nothing it may call gives one as written.
 *
 * @param describe a command as written, for its description.
 */
internal fun flowInfo(loaded: LoadedFlow, describe: (FlowCommand) -> String): FlowInfo =
    FlowInfoMapping(loaded.subflows, describe).flow(loaded.flow, loaded.warnings) { list, index -> CommandIds.inFlow(list, index) }

private class FlowInfoMapping(private val subflows: Map<Path, Flow>, private val describe: (FlowCommand) -> String) {

    /**
     * @param warnings what to mention about the flow though it loads.
     * @param idOf the id of the command at a position in one of [flow]'s three lists.
     */
    fun flow(flow: Flow, warnings: List<Diagnostic>, idOf: (FlowList, Int) -> String): FlowInfo {
        val header = flow.header
        val list = { commands: List<FlowCommand>, list: FlowList ->
            commands.mapIndexed { index, command -> command(command, idOf(list, index)) }
        }
        return FlowInfo(
            name = header.name ?: withoutExtension(header.file.fileName.toString()),
            tags = header.tags,
            appId = null,
            properties = emptyMap(),
            files = flow.files.map { it.path },
            warnings = warnings,
            onFlowStart = list(header.onFlowStart, FlowList.OnFlowStart),
            commands = list(flow.commands, FlowList.Commands),
            onFlowComplete = list(header.onFlowComplete, FlowList.OnFlowComplete),
        )
    }

    private fun command(command: FlowCommand, id: String): CommandInfo {
        val toRun = (command as? RunFlowCommand)?.flow
        val inside = when (command) {
            is RunFlowCommand -> (toRun as? FlowToRun.Inline)?.commands.orEmpty()
            is RepeatCommand -> command.commands
            is RetryCommand -> command.commands
            is RunScriptCommand, is DeviceCommand -> emptyList()
        }
        return CommandInfo(
            id = id,
            name = command.name,
            description = describe(command),
            file = command.at.file,
            startLine = command.at.startLine,
            endLine = command.at.endLine,
            subcommands = inside.mapIndexed { index, written -> command(written, CommandIds.subcommand(id, index)) },
            subflow = (toRun as? FlowToRun.InFile)?.let { (file) ->
                flow(subflows.getValue(file.path), warnings = emptyList()) { list, index -> CommandIds.inSubflow(id, list, index) }
            },
        )
    }

    private fun withoutExtension(fileName: String): String = fileName.substringBeforeLast('.').ifEmpty { fileName }
}
