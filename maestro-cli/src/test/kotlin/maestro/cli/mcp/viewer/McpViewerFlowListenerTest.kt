package maestro.cli.mcp.viewer

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import maestro.cli.runner.FlowEventFixtures.assertionFailed
import maestro.cli.runner.FlowEventFixtures.command
import maestro.cli.runner.FlowEventFixtures.flow
import maestro.cli.runner.FlowEventFixtures.flowStarted
import maestro.cli.runner.FlowEventFixtures.stepFinished
import maestro.cli.runner.FlowEventFixtures.stepStarted
import maestro.flowexecutor.contract.CommandInfo
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.StepOutcome
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.nio.file.Paths

class McpViewerFlowListenerTest {

    private val file: Path = Paths.get("/workspace/flow.yaml")
    private val published = mutableListOf<ViewerEvent.FlowState>()

    private fun listener(flow: FlowInfo?, source: String?) = McpViewerFlowListener(
        flowInfo = { flow },
        sourceOf = { source },
        publish = { published += it as ViewerEvent.FlowState },
    )

    private fun written(id: String, lines: IntRange, subcommands: List<CommandInfo> = emptyList()) =
        command(id, "described").copy(file = file, startLine = lines.first, endLine = lines.last, subcommands = subcommands)

    private fun flowOf(vararg commands: CommandInfo) = flow(commands = commands.toList())

    private fun last() = published.last().commands

    @Test
    fun `a flow that starts shows each command as written, pending, with nested commands one level in`() = runBlocking {
        // Given
        val source = """
            appId: com.example
            ---
            - launchApp
            - tapOn:
                id: continue
            - repeat:
                times: 2
                commands:
                  - back
        """.trimIndent()
        val flow = flowOf(
            written("/commands/0", 3..3),
            written("/commands/1", 4..5),
            written("/commands/2", 6..9, subcommands = listOf(written("/commands/2/subcommands/0", 9..9))),
        )

        // When
        listener(flow, source).onFlowStarted(flowStarted())

        // Then
        assertThat(last().map { it.yaml }).containsExactly(
            "launchApp",
            "tapOn:\n    id: continue",
            "repeat:\n    times: 2\n    commands:\n      - back",
            "back",
        ).inOrder()
        assertThat(last().map { it.depth }).containsExactly(0, 0, 0, 1).inOrder()
        assertThat(last().map { it.status }.distinct()).containsExactly(CommandStatus.PENDING)
    }

    @Test
    fun `a command shows its description when its file cannot be read`() = runBlocking {
        listener(flowOf(written("/commands/0", 3..3)), source = null).onFlowStarted(flowStarted())

        assertThat(last().single().yaml).isEqualTo("described")
    }

    @Test
    fun `a command is started, then completed`() = runBlocking {
        // Given
        val listener = listener(flowOf(written("/commands/0", 1..1), written("/commands/1", 2..2)), "- launchApp\n- back\n")
        listener.onFlowStarted(flowStarted())

        // When
        listener.onStepStarted(stepStarted(0, "/commands/0"))
        val whileRunning = last().map { it.status }
        listener.onStepFinished(stepFinished(0, StepOutcome.Passed))

        // Then
        assertThat(whileRunning).containsExactly(CommandStatus.STARTED, CommandStatus.PENDING).inOrder()
        assertThat(last().map { it.status }).containsExactly(CommandStatus.COMPLETED, CommandStatus.PENDING).inOrder()
    }

    @Test
    fun `a skipped command and a warned one are both shown as skipped`() = runBlocking {
        // Given
        val listener = listener(flowOf(written("/commands/0", 1..1), written("/commands/1", 2..2)), "- launchApp\n- back\n")
        listener.onFlowStarted(flowStarted())

        // When
        listener.onStepStarted(stepStarted(0, "/commands/0"))
        listener.onStepFinished(stepFinished(0, StepOutcome.Skipped("The command's condition was not met")))
        listener.onStepStarted(stepStarted(1, "/commands/1"))
        listener.onStepFinished(stepFinished(1, StepOutcome.Warned(assertionFailed("Element not found"))))

        // Then
        assertThat(last().map { it.status }).containsExactly(CommandStatus.SKIPPED, CommandStatus.SKIPPED).inOrder()
        assertThat(last().map { it.errorMessage }).containsExactly(null, null)
    }

    @Test
    fun `a failed command shows why, and the commands still pending are shown as skipped`() = runBlocking {
        // Given
        val listener = listener(
            flowOf(written("/commands/0", 1..1), written("/commands/1", 2..2), written("/commands/2", 3..3)),
            "- launchApp\n- tapOn: Continue\n- back\n",
        )
        listener.onFlowStarted(flowStarted())
        listener.onStepStarted(stepStarted(0, "/commands/0"))
        listener.onStepFinished(stepFinished(0, StepOutcome.Passed))

        // When
        listener.onStepStarted(stepStarted(1, "/commands/1"))
        listener.onStepFinished(stepFinished(1, StepOutcome.Failed(assertionFailed("Element not found: Continue"))))

        // Then
        assertThat(last().map { it.status })
            .containsExactly(CommandStatus.COMPLETED, CommandStatus.FAILED, CommandStatus.SKIPPED).inOrder()
        assertThat(last()[1].errorMessage).isEqualTo("Element not found: Continue")
    }

    @Test
    fun `a command that runs again is started again`() = runBlocking {
        // Given
        val body = written("/commands/0/subcommands/0", 3..3)
        val listener = listener(flowOf(written("/commands/0", 1..3, subcommands = listOf(body))), "- repeat:\n    commands:\n      - back\n")
        listener.onFlowStarted(flowStarted())
        listener.onStepStarted(stepStarted(0, "/commands/0"))
        listener.onStepStarted(stepStarted(1, body.id, parent = 0))
        listener.onStepFinished(stepFinished(1, StepOutcome.Passed))

        // When
        listener.onStepStarted(stepStarted(2, body.id, parent = 0))

        // Then
        assertThat(last().map { it.status }).containsExactly(CommandStatus.STARTED, CommandStatus.STARTED).inOrder()
    }

    @Test
    fun `a step of a command that is not among the flow's commands changes nothing`() = runBlocking {
        // Given
        val listener = listener(flowOf(written("/commands/0", 1..1)), "- launchApp\n")
        listener.onFlowStarted(flowStarted())
        val before = last()

        // When
        listener.onStepStarted(stepStarted(0, "/onFlowStart/0"))
        listener.onStepFinished(stepFinished(0, StepOutcome.Passed))

        // Then
        assertThat(last()).isEqualTo(before)
    }

    @Test
    fun `the next flow replaces the commands shown, and its rows come after the earlier ones`() = runBlocking {
        // Given
        val listener = listener(flowOf(written("/commands/0", 1..1)), "- launchApp\n")
        listener.onFlowStarted(flowStarted())
        val first = last().single()

        // When
        listener.onFlowStarted(flowStarted())

        // Then
        val second = last().single()
        assertThat(second.commandId.toInt()).isGreaterThan(first.commandId.toInt())
        assertThat(second.status).isEqualTo(CommandStatus.PENDING)
    }

    @Test
    fun `a flow that does not load shows no commands`() = runBlocking {
        listener(flow = null, source = null).onFlowStarted(flowStarted())

        assertThat(last()).isEmpty()
    }
}

/**
 * The viewer used to show the exact span of the source a command was parsed from. These flows are read by
 * the Maestro 2 executor, and what the listener shows is compared with that span.
 */
class McpViewerFlowListenerSourceSpanTest {

    @org.junit.jupiter.api.io.TempDir
    lateinit var workspace: Path

    private fun shownAndSpans(yaml: String): Pair<List<String>, List<String>> {
        val path = workspace.resolve("flow.yaml")
        val flowFile = maestro.flowexecutor.contract.FlowFile(path, path.parent, text = yaml)
        val flow = maestro.flowexecutor.maestro2.Maestro2FlowExecutor().readFlow(flowFile)
        val published = mutableListOf<ViewerEvent.FlowState>()
        val listener = McpViewerFlowListener({ flow }, { yaml }, { published += it as ViewerEvent.FlowState })
        runBlocking { listener.onFlowStarted(flowStarted()) }

        val spans = mutableListOf<String>()
        fun span(command: maestro.orchestra.MaestroCommand) {
            command.sourceInfo?.let { spans += it.source.substring(it.startOffset, it.endOffset) }
            (command.asCommand() as? maestro.orchestra.CompositeCommand)?.subCommands()?.forEach(::span)
        }
        maestro.orchestra.yaml.MaestroFlowParser.parseFlow(path, yaml, maestro.utils.FileAccessScope.everything).forEach(::span)
        return published.last().commands.map { it.yaml } to spans
    }

    @Test
    fun `commands written one to a list item show the span they were parsed from`() {
        val (shown, spans) = shownAndSpans(
            """
            |appId: com.example
            |---
            |- launchApp # start clean
            |# a comment between commands
            |- tapOn:
            |    id: continue # the big button
            |    optional: true
            |
            |-   inputText: hello
            |- repeat:
            |    times: 2
            |    commands:
            |      - back # twice
            |      - tapOn:
            |          text: Next
            |- runFlow:
            |    when:
            |      visible: Later
            |    commands:
            |      - tapOn: Later
            |-
            |  scroll
            |- assertVisible: "a: b # not a comment"
            """.trimMargin(),
        )

        assertThat(shown).isEqualTo(spans)
    }

    @Test
    fun `commands that share a line each show that whole line, where the span ran from the command to the line's end`() {
        // A command is known by its lines and not by its column, so the two cannot be told apart here.
        val (shown, spans) = shownAndSpans("appId: com.example\n---\n[launchApp, back]\n")

        assertThat(spans).containsExactly("launchApp, back]", "back]").inOrder()
        assertThat(shown).containsExactly("[launchApp, back]", "[launchApp, back]").inOrder()
    }
}
