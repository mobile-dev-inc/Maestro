package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.contract.CommandIds
import maestro.flowexecutor.contract.CommandIds.FlowList
import maestro.flowexecutor.contract.CommandInfo
import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.maestro3.commands.DeviceCommand
import maestro.flowexecutor.maestro3.commands.Flow
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.FlowHeader
import maestro.flowexecutor.maestro3.commands.FlowToRun
import maestro.flowexecutor.maestro3.commands.LoadedFlow
import maestro.flowexecutor.maestro3.commands.RepeatCommand
import maestro.flowexecutor.maestro3.commands.RetryCommand
import maestro.flowexecutor.maestro3.commands.RunFlowCommand
import maestro.flowexecutor.maestro3.commands.RunScriptCommand
import maestro.flowexecutor.maestro3.commands.flowName
import java.nio.file.Path

/**
 * What `readFlow` says about [loaded]: the flow as written, with nothing evaluated. A command's id is where it
 * is, from the top-level flow down, so it is the same each time the same text is read.
 *
 * The loader may not read a field that can hold a script, so what gives one as written is passed in.
 *
 * @param describe a command as written, for its description.
 * @param appIdAsWritten the `appId` of a flow's header as written, or null when the flow names no app.
 */
internal fun flowInfo(loaded: LoadedFlow, describe: (FlowCommand) -> String, appIdAsWritten: (FlowHeader) -> String?): FlowInfo =
    FlowInfoMapping(loaded.subflows, describe, appIdAsWritten)
        .flow(loaded.flow, loaded.warnings) { list, index -> CommandIds.inFlow(list, index) }

private class FlowInfoMapping(
    private val subflows: Map<Path, Flow>,
    private val describe: (FlowCommand) -> String,
    private val appIdAsWritten: (FlowHeader) -> String?,
) {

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
            name = flowName(header),
            tags = header.tags,
            appId = appIdAsWritten(header),
            properties = emptyMap(),
            files = flow.files.map { it.reported },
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
}
