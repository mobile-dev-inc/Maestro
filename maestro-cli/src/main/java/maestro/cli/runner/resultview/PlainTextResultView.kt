package maestro.cli.runner.resultview

import maestro.cli.engine.FlowRun
import maestro.utils.chunkStringByWordCount

/** Prints a flow line by line as it runs, for output that cannot be drawn over: each thing once, as it happens. */
internal class PlainTextResultView : ResultView {

    private val printed = mutableSetOf<String>()

    private val terminalStatuses = setOf(
        FlowRun.Status.COMPLETED,
        FlowRun.Status.FAILED,
        FlowRun.Status.SKIPPED,
        FlowRun.Status.WARNED,
    )

    private inline fun printOnce(key: String, block: () -> Unit) {
        if (printed.add(key)) block()
    }

    override fun setState(state: UiState) {
        when (state) {
            is UiState.Running -> renderRunningState(state.flow)
            is UiState.Error -> println(state.message)
        }
    }

    private fun renderRunningState(flow: FlowProgress) {
        flow.device?.let {
            printOnce("device") { println("Running on $it") }
        }

        if (flow.onStart.isNotEmpty()) {
            printOnce("onFlowStart") { println("  > On Flow Start") }
            renderCommands(flow.onStart, prefix = "onFlowStart")
        }

        printOnce("flowName:${flow.name}") { println(" > Flow ${flow.name}") }

        renderCommands(flow.commands, prefix = "main")

        if (flow.onComplete.isNotEmpty()) {
            printOnce("onFlowComplete") { println("  > On Flow Complete") }
            renderCommands(flow.onComplete, prefix = "onFlowComplete")
        }
    }

    private fun renderCommands(commands: List<FlowProgress.Command>, indent: Int = 0, prefix: String = "") {
        for ((index, command) in commands.withIndex()) {
            renderCommand(command, indent, "$prefix:$index")
        }
    }

    private fun renderCommand(command: FlowProgress.Command, indent: Int, key: String) {
        if (command.hidden) return

        val desc = command.text
        val pad = "  ".repeat(indent)

        if (command.commands != null) {
            // A command that runs others: a line as it starts, the commands it runs, and a line as it ends.
            if (command.status != FlowRun.Status.PENDING) {
                printOnce("$key:start") { println("$pad$desc...") }
            }

            command.onStart?.let { commands ->
                printOnce("$key:onStart") { println("$pad  > On Flow Start") }
                renderCommands(commands, indent + 1, "$key:subOnStart")
            }

            renderCommands(command.commands, indent + 1, "$key:sub")

            command.onComplete?.let { commands ->
                printOnce("$key:onComplete") { println("$pad  > On Flow Complete") }
                renderCommands(commands, indent + 1, "$key:subOnComplete")
            }

            if (command.status in terminalStatuses) {
                printOnce("$key:complete") { println("$pad$desc... ${command.status.name}") }
            }
        } else {
            when (command.status) {
                FlowRun.Status.RUNNING -> {
                    printOnce("$key:start") { print("$pad$desc...") }
                }

                in terminalStatuses -> {
                    printOnce("$key:start") { print("$pad$desc...") }
                    printOnce("$key:complete") {
                        println(" ${command.status.name}")
                        command.insight?.let { renderInsight(it, indent + 1) }
                    }
                }

                else -> {}
            }
        }
    }

    private fun renderInsight(insight: FlowRun.Insight, indent: Int) {
        println("\n")
        val level = insight.level.replaceFirstChar(Char::uppercase)
        print(" ".repeat(indent) + level + ":")
        insight.message.chunkStringByWordCount(12).forEach { chunkedMessage ->
            print(" ".repeat(indent))
            print(chunkedMessage)
            print("\n")
        }
    }
}
