package maestro.flowexecutor.contract

/**
 * Builds command ids. A command id is an RFC 6901 JSON Pointer from the top-level [FlowInfo] to the command,
 * made of the names of the fields it passes through and the command's zero-based position in each list.
 *
 * | Command | Id |
 * |---|---|
 * | The first `onFlowStart` command | `/onFlowStart/0` |
 * | The first command | `/commands/0` |
 * | The second command written inside it | `/commands/0/subcommands/1` |
 * | The first command of the file the second command runs | `/commands/1/subflow/commands/0` |
 * | That file's first `onFlowStart` command | `/commands/1/subflow/onFlowStart/0` |
 * | The first `onFlowComplete` command | `/onFlowComplete/0` |
 *
 * The format is part of the contract. A client may compare ids as strings, or resolve one against what
 * [FlowExecutor.readFlow] returned with [commandAt]. Because an id says where the command is,
 * [FlowExecutor.readFlow] and [FlowExecutor.execute] give the same command the same id without sharing any
 * state, and a subflow used twice gives two different sets of ids.
 */
object CommandIds {

    /** One of the three lists of commands a flow has. [field] is the name of the [FlowInfo] field, as an id writes it. */
    enum class FlowList(val field: String) {
        /** The hook that executes before the flow's commands. */
        OnFlowStart(FlowInfo::onFlowStart.name),

        /** The flow's commands. */
        Commands(FlowInfo::commands.name),

        /** The hook that executes after the flow's commands. */
        OnFlowComplete(FlowInfo::onFlowComplete.name),
    }

    /** The name of [CommandInfo.subcommands], as an id writes it. */
    val SUBCOMMANDS: String = CommandInfo::subcommands.name

    /** The name of [CommandInfo.subflow], as an id writes it. */
    val SUBFLOW: String = CommandInfo::subflow.name

    /**
     * The id of the command at [index] in a list of the top-level flow.
     *
     * @throws IllegalArgumentException when [index] is negative.
     */
    fun inFlow(list: FlowList, index: Int): String = "/${list.field}/${checked(index)}"

    /**
     * The id of the command at [index] in a list of a subflow.
     *
     * @param runFlowId the id of the command that runs the subflow file.
     * @throws IllegalArgumentException when [index] is negative.
     */
    fun inSubflow(runFlowId: String, list: FlowList, index: Int): String = "$runFlowId/$SUBFLOW/${list.field}/${checked(index)}"

    /**
     * The id of the command at [index] among the commands written inside another command.
     *
     * @param parentId the id of the command this one is written inside.
     * @throws IllegalArgumentException when [index] is negative.
     */
    fun subcommand(parentId: String, index: Int): String = "$parentId/$SUBCOMMANDS/${checked(index)}"

    private fun checked(index: Int): Int {
        require(index >= 0) { "A command's index cannot be negative, but was $index" }
        return index
    }
}

/**
 * The command a command id points at in this flow, which is the top-level flow [FlowExecutor.readFlow]
 * returned. It is null for a string that does not lead to a command: one that is not a pointer, one that
 * names a field or an index that is not there, or one that stops at a subflow. It never throws.
 */
fun FlowInfo.commandAt(id: String): CommandInfo? {
    if (!id.startsWith("/")) return null
    return commandIn(this, id.substring(1).split("/"))
}

private fun commandIn(flow: FlowInfo, tokens: List<String>): CommandInfo? {
    val list = when (tokens.getOrNull(0)) {
        CommandIds.FlowList.OnFlowStart.field -> flow.onFlowStart
        CommandIds.FlowList.Commands.field -> flow.commands
        CommandIds.FlowList.OnFlowComplete.field -> flow.onFlowComplete
        else -> return null
    }
    val command = indexIn(tokens.getOrNull(1))?.let { list.getOrNull(it) } ?: return null
    return commandFrom(command, tokens.drop(2))
}

private fun commandFrom(command: CommandInfo, tokens: List<String>): CommandInfo? = when (tokens.firstOrNull()) {
    null -> command
    CommandIds.SUBFLOW -> command.subflow?.let { commandIn(it, tokens.drop(1)) }
    CommandIds.SUBCOMMANDS ->
        indexIn(tokens.getOrNull(1))?.let { command.subcommands.getOrNull(it) }?.let { commandFrom(it, tokens.drop(2)) }
    else -> null
}

/** A JSON Pointer's array index: digits, with no leading zero unless it is zero. */
private fun indexIn(token: String?): Int? {
    if (token == null || token.isEmpty() || token.any { it !in '0'..'9' }) return null
    if (token.length > 1 && token.startsWith("0")) return null
    return token.toIntOrNull()
}
