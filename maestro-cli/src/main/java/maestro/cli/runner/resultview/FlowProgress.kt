package maestro.cli.runner.resultview

import maestro.cli.engine.FlowRun

/**
 * A flow as its run has it so far: the commands the engine listed as the flow started, with what it has said
 * of each since. It is what a [ResultView] draws.
 */
internal class FlowProgress(
    flow: FlowRun.Flow,
    /** What the device is called, to say where the flow runs. */
    val device: String?,
) {

    class Command(listed: FlowRun.Command) {
        val id = listed.id
        val hidden = listed.hidden

        /** What describes it, which changes once its scripts are evaluated. */
        var text = listed.text
        var status = FlowRun.Status.PENDING
        var runs: Int? = null
        var logs: List<String> = emptyList()
        var insight: FlowRun.Insight? = null

        /** The commands it runs, and what the flow it runs has before and after them. Null when it has none such. */
        val onStart = listed.onStart?.map(::Command)
        val commands = listed.commands?.map(::Command)
        val onComplete = listed.onComplete?.map(::Command)
    }

    val name = flow.name
    val onStart = flow.onStart.map(::Command)
    val commands = flow.commands.map(::Command)
    val onComplete = flow.onComplete.map(::Command)

    private val byId = HashMap<String, Command>().also { index ->
        fun take(commands: List<Command>?) {
            commands?.forEach { command ->
                index[command.id] = command
                take(command.onStart)
                take(command.commands)
                take(command.onComplete)
            }
        }
        take(onStart)
        take(commands)
        take(onComplete)
    }

    /** Takes what is new about a command. False when it is about none of the commands the flow was listed with. */
    fun update(update: FlowRun.CommandUpdate): Boolean {
        val command = byId[update.id] ?: return false
        update.status?.let { command.status = it }
        update.text?.let { command.text = it }
        update.runs?.let { command.runs = it }
        update.logs?.let { command.logs = it }
        update.insight?.let { insight -> command.insight = insight.takeUnless { it.level == "none" } }
        return true
    }
}
