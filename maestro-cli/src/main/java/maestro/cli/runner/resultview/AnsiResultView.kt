package maestro.cli.runner.resultview

import maestro.cli.engine.FlowRun
import maestro.utils.chunkStringByWordCount
import org.jline.jansi.Ansi

/**
 * Draws a flow on a terminal that can be drawn over: each time something changes, the whole flow again, in
 * the place of what was drawn before.
 */
internal class AnsiResultView(
    /** A line under the commands that says what the user may do, when there is such a thing. */
    private val prompt: String? = null,
    /** Keeps each screen that is drawn, for a video of the run. */
    private val frameRecorder: FrameRecorder? = null,
    /** False draws for the recorder only, where the terminal shows the flow another way. */
    private val printToTerminal: Boolean = true,
) : ResultView {

    // The screen last printed, so the next one can blank it out first.
    private var previousFrame: String? = null

    init {
        if (printToTerminal) println(Ansi.ansi().eraseScreen())
    }

    override fun setState(state: UiState) {
        when (state) {
            is UiState.Running -> renderRunningState(state.flow)
            is UiState.Error -> renderErrorState(state)
        }
    }

    private fun renderErrorState(state: UiState.Error) {
        renderFrame {
            fgRed()
            render(state.message)
            render("\n")
        }
    }

    private fun renderRunningState(flow: FlowProgress) = renderFrame {
        flow.device?.let {
            render("Running on $it\n")
        }
        render("\n")
        if (flow.onStart.isNotEmpty()) {
            render(" ║\n")
            render(" ║  > On Flow Start\n")
            render(" ║\n")
            renderCommands(flow.onStart)
        }
        render(" ║\n")
        render(" ║  > Flow: ${flow.name}\n")
        render(" ║\n")
        renderCommands(flow.commands)
        render(" ║\n")
        if (flow.onComplete.isNotEmpty()) {
            render(" ║\n")
            render(" ║  > On Flow Complete\n")
            render(" ║\n")
            renderCommands(flow.onComplete)
        }
        renderPrompt()
    }

    private fun Ansi.renderPrompt() {
        prompt?.let {
            render(" ║\n")
            render(" ║  $prompt\n")
        }
    }

    private fun Ansi.renderCommands(
        commands: List<FlowProgress.Command>,
        indent: Int = 0,
    ) {
        commands
            .filter { !it.hidden }
            .forEach { renderCommand(it, indent) }
    }

    private fun Ansi.renderCommand(command: FlowProgress.Command, indent: Int) {
        val statusSymbol = status(command.status)

        fgDefault()
        renderLineStart(indent)
        render(statusSymbol)
        render(" ".repeat(2))

        renderCommandDescriptionSafely(command.text)

        val runs = command.runs
        if (command.status == FlowRun.Status.SKIPPED) {
            render(" (skipped)")
        } else if (command.status == FlowRun.Status.WARNED) {
            render(" (warned)")
        } else if (runs != null) {
            val timesWord = if (runs == 1) "time" else "times"
            render(" (completed $runs $timesWord)")
        }

        render("\n")

        if (command.logs.isNotEmpty()) {
            printLogMessages(indent, command.logs)
        }

        command.insight?.let { printInsight(indent, it) }

        // What a command runs is shown while it runs, and where it failed, from the first of them that is shown.
        fun List<FlowProgress.Command>?.anyStarted() = this?.any { !it.hidden && it.status != FlowRun.Status.PENDING } ?: false
        val expandSubCommands = command.status in setOf(FlowRun.Status.RUNNING, FlowRun.Status.FAILED) &&
            (command.commands.anyStarted() || command.onStart.anyStarted() || command.onComplete.anyStarted())

        if (expandSubCommands) {
            command.onStart?.let {
                render(" ║\n")
                render(" ║  > On Flow Start\n")
                render(" ║\n")
                renderCommands(it)
            }

            command.commands?.let { subCommands ->
                renderCommands(subCommands, indent + 1)
            }

            command.onComplete?.let {
                render(" ║\n")
                render(" ║  > On Flow Complete\n")
                render(" ║\n")
                renderCommands(it)
            }
        }
    }

    private fun Ansi.renderCommandDescriptionSafely(description: String) {
        val regex = "(?<!\\\\)\\\$\\{.*?}".toRegex()

        var lastIndex = 0
        regex.findAll(description).forEach { match ->
            a(description.substring(lastIndex, match.range.first))
            fgCyan().a(match.value).reset()
            lastIndex = match.range.last + 1
        }

        if (lastIndex < description.length) {
            a(description.substring(lastIndex))
        }
    }

    private fun Ansi.printLogMessages(indent: Int, logs: List<String>) {
        renderLineStart(indent + 1)
        render("   ")   // Space that a status symbol would normally occupy
        render("@|yellow Log messages:|@\n")

        logs.forEach {
            renderLineStart(indent + 2)
            render("   ")   // Space that a status symbol would normally occupy
            a(it)           // Append literal text; bypasses Jansi @|...|@ markup parsing
            render("\n")
        }
    }

    private fun Ansi.printInsight(indent: Int, insight: FlowRun.Insight) {
        val color = when (insight.level) {
            "warning" -> "yellow"
            "info" -> "cyan"
            else -> "default"
        }
        val level = insight.level.replaceFirstChar(Char::uppercase)
        renderLineStart(indent + 1)
        render("   ")   // Space that a status symbol would normally occupy
        render("@|$color $level:|@\n")

        insight.message.split("\n").forEach { paragraph ->
            paragraph.chunkStringByWordCount(12).forEach { chunkedMessage ->
                renderLineStart(indent + 2)
                render("   ")   // Space that a status symbol would normally occupy
                render(chunkedMessage)
                render("\n")
            }
        }
    }

    private fun Ansi.renderLineStart(indent: Int) {
        render(" ║    ")
        repeat(indent) {
            render("  ")
        }
    }

    private fun renderFrame(block: Ansi.() -> Any) {
        val frame = StringBuilder().apply {
            val ansi = Ansi().cursor(0, 0)
            ansi.block()
            append(ansi)
        }.toString()
        frameRecorder?.record(frame)
        if (printToTerminal) printFrame(frame)
    }

    private fun printFrame(frame: String) {
        // Clear previous frame
        previousFrame?.let { previousFrame ->
            val lines = previousFrame.lines()
            val height = lines.size
            val width = lines.maxOf { it.length }
            Ansi.ansi().let { ansi ->
                ansi.cursor(0, 0)
                repeat(height) {
                    ansi.render(" ".repeat(width))
                    ansi.render("\n")
                }
                ansi.cursor(0, 0)
                println(ansi)
            }
        }
        print(frame)
        previousFrame = frame
    }

    private fun status(status: FlowRun.Status): String {
        return when (status) {
            FlowRun.Status.COMPLETED -> "✅ "
            FlowRun.Status.FAILED -> "❌ "
            FlowRun.Status.RUNNING -> "⏳ "
            FlowRun.Status.PENDING -> "\uD83D\uDD32 " // 🔲
            FlowRun.Status.WARNED -> "⚠️ "
            FlowRun.Status.SKIPPED -> "⚪️ "
        }
    }
}
