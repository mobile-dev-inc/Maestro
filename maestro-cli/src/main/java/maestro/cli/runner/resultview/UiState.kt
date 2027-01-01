package maestro.cli.runner.resultview

import maestro.device.Device
import maestro.orchestra.debug.CommandStatus
import maestro.utils.Insight

sealed class UiState {

    data class Error(val message: String) : UiState()

    data class Running(
        val flowName: String,
        val device: Device? = null,
        val onFlowStartCommands: List<CommandRow> = emptyList(),
        val onFlowCompleteCommands: List<CommandRow> = emptyList(),
        val commands: List<CommandRow>,
    ) : UiState()

}

/**
 * One command of a flow as a view shows it. It is plain data: a view needs nothing else to draw the row, and
 * knows nothing about how the flow is executed.
 *
 * @property description the text of the row. It is the command as written until the command has been
 * evaluated, and the evaluated command after that.
 * @property subCommands the commands inside this one, for a command that holds others (a `runFlow`, a
 * `repeat` or a `retry`). Null for a command that holds none, which is how a view tells the two apart.
 * @property subOnStartCommands the `onFlowStart` hook of the flow this command runs. Null when it has none.
 * @property subOnCompleteCommands the `onFlowComplete` hook of the flow this command runs. Null when it has none.
 * @property numberOfRuns how many passes a `repeat` has completed. Null for any other command, and for a
 * `repeat` that has not completed a pass.
 * @property logMessages what scripts printed while this command, or a command inside it, was executing.
 * @property insight a warning to show under the row, such as why an optional command did not pass.
 */
data class CommandRow(
    val status: CommandStatus,
    val description: String,
    val subOnStartCommands: List<CommandRow>? = null,
    val subOnCompleteCommands: List<CommandRow>? = null,
    val numberOfRuns: Int? = null,
    val subCommands: List<CommandRow>? = null,
    val logMessages: List<String> = emptyList(),
    val insight: Insight = Insight("", Insight.Level.NONE),
)
