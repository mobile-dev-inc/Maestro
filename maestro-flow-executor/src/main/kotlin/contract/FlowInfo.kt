package maestro.flowexecutor.contract

import java.nio.file.Path

/**
 * What [FlowExecutor.readFlow] says about a flow: its config, the files it depends on and its commands as
 * written.
 *
 * The hooks are not in [commands]. [commands] is a sequence: each entry executes after the one before, and
 * a failure stops the rest. [onFlowComplete] executes even when a command fails, so it is not part of that
 * sequence.
 *
 * A subflow is also described by a `FlowInfo`, with its own name and hooks (see [CommandInfo.subflow]).
 *
 * The flow's `env` is not here, because no caller needs it from a read.
 *
 * @property name the flow's name. It falls back to the file name without its extension.
 * @property tags the flow's tags.
 * @property appId the app id as written in the flow. It may contain `${...}`, which only an execution can
 * evaluate. Null when the flow names no app.
 * @property properties the flow's properties, which reports may print. Empty for a flow format that has none.
 * @property files every file the flow depends on, including its subflows' files, as one flat list.
 * @property warnings remarks about a flow that loads, such as a deprecated key.
 * @property onFlowStart the commands of the hook that executes before [commands].
 * @property commands the flow's commands as written. This is not a prediction of steps: a loop appears once.
 * @property onFlowComplete the commands of the hook that executes after [commands], even when one fails.
 */
data class FlowInfo(
    val name: String,
    val tags: List<String>,
    val appId: String?,
    val properties: Map<String, String>,
    val files: List<Path>,
    val warnings: List<Diagnostic>,
    val onFlowStart: List<CommandInfo>,
    val commands: List<CommandInfo>,
    val onFlowComplete: List<CommandInfo>,
)

/**
 * One command as written in a flow.
 *
 * @property id the command's id. It is the same in [FlowExecutor.readFlow] and in the [StepStarted] events
 * of [FlowExecutor.execute] for the same file text, and the two calls share no state. So an id says where
 * the command is, instead of counting commands in the order they were loaded. A subflow used twice gives
 * two sets of commands at the same file and line, so "where" is the path of positions from the top-level
 * flow down through each subflow. [CommandIds] builds ids of that form.
 * @property name the command's name, such as `tapOn`.
 * @property description the command described as written, with nothing evaluated.
 * @property file the file the command is written in.
 * @property startLine the command's first line in [file].
 * @property endLine the command's last line in [file].
 * @property children the commands written inside this one, such as the body of a loop or a retry, or the
 * inline commands of a command that runs them as a group.
 * @property subflow set only for a command that runs another flow file. It describes that file.
 */
data class CommandInfo(
    val id: String,
    val name: String,
    val description: String,
    val file: Path,
    val startLine: Int,
    val endLine: Int,
    val children: List<CommandInfo>,
    val subflow: FlowInfo?,
)
