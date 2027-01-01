package maestro.cli.runner

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import maestro.cli.runner.FlowEventFixtures.assertionFailed
import maestro.cli.runner.FlowEventFixtures.command
import maestro.cli.runner.FlowEventFixtures.flow
import maestro.cli.runner.FlowEventFixtures.flowFinished
import maestro.cli.runner.FlowEventFixtures.scriptFailed
import maestro.cli.runner.FlowEventFixtures.stepFinished
import maestro.cli.runner.FlowEventFixtures.stepStarted
import maestro.cli.runner.resultview.CommandRow
import maestro.cli.runner.resultview.ResultView
import maestro.cli.runner.resultview.UiState
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.StepOutcome
import maestro.orchestra.debug.CommandStatus
import maestro.orchestra.debug.CommandStatus.COMPLETED
import maestro.orchestra.debug.CommandStatus.FAILED
import maestro.orchestra.debug.CommandStatus.PENDING
import maestro.orchestra.debug.CommandStatus.RUNNING
import maestro.orchestra.debug.CommandStatus.SKIPPED
import maestro.orchestra.debug.CommandStatus.WARNED
import maestro.utils.Insight
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class StepViewListenerTest {

    private class RecordingView : ResultView {
        val states = mutableListOf<UiState>()

        override fun setState(state: UiState) {
            states += state
        }

        val running: UiState.Running get() = states.last() as UiState.Running
        val commands: List<CommandRow> get() = running.commands
    }

    private val view = RecordingView()
    private val printed = ByteArrayOutputStream()
    private lateinit var originalOut: PrintStream

    @BeforeEach
    fun setUp() {
        originalOut = System.out
        System.setOut(PrintStream(printed))
    }

    @AfterEach
    fun tearDown() {
        System.setOut(originalOut)
    }

    private val tap = command("/commands/0", "Tap on \${BUTTON}")
    private val assert = command("/commands/1", "Assert that \"Hello\" is visible")

    @Test
    fun `shows every command as pending before the flow starts, with the commands inside a subflow and its hooks`() {
        // Given
        val subflow = flow(
            name = "sub",
            onFlowStart = listOf(command("/commands/0/subflow/onFlowStart/0", "Before the subflow")),
            commands = listOf(command("/commands/0/subflow/commands/0", "Inside the subflow")),
        )
        val flow = flow(
            name = "Checkout",
            onFlowStart = listOf(command("/onFlowStart/0", "Clear state")),
            commands = listOf(
                command("/commands/0", "Run sub.yaml", name = "runFlow", subflow = subflow),
                command("/commands/1", "Repeat 2 times", name = "repeat", subcommands = listOf(command("/commands/1/subcommands/0", "Scroll"))),
                command("/commands/2", "Tap on Pay"),
            ),
            onFlowComplete = listOf(command("/onFlowComplete/0", "Log out")),
        )

        // When
        StepViewListener(flow, device = null, view = view).showPending()

        // Then
        assertThat(view.states.single()).isEqualTo(
            UiState.Running(
                flowName = "Checkout",
                onFlowStartCommands = listOf(CommandRow(PENDING, "Clear state")),
                onFlowCompleteCommands = listOf(CommandRow(PENDING, "Log out")),
                commands = listOf(
                    CommandRow(
                        status = PENDING,
                        description = "Run sub.yaml",
                        subOnStartCommands = listOf(CommandRow(PENDING, "Before the subflow")),
                        subCommands = listOf(CommandRow(PENDING, "Inside the subflow")),
                    ),
                    CommandRow(PENDING, "Repeat 2 times", subCommands = listOf(CommandRow(PENDING, "Scroll"))),
                    CommandRow(PENDING, "Tap on Pay"),
                ),
            ),
        )
    }

    @Test
    fun `a command that starts is shown as written first, and then as it was evaluated`() = runBlocking {
        // Given
        val listener = StepViewListener(flow(commands = listOf(tap, assert)), device = null, view = view)

        // When
        listener.onStepStarted(stepStarted(0, tap.id, description = "Tap on Pay"))

        // Then
        val shown = view.states.map { (it as UiState.Running).commands.first() }
        assertThat(shown).containsExactly(
            CommandRow(RUNNING, "Tap on \${BUTTON}"),
            CommandRow(RUNNING, "Tap on Pay"),
        ).inOrder()
    }

    @Test
    fun `a step's outcome becomes its command's status`() = runBlocking {
        // Given
        val commands = (0..3).map { command("/commands/$it", "Command $it") }
        val listener = StepViewListener(flow(commands = commands), device = null, view = view)
        val outcomes = listOf(
            StepOutcome.Passed,
            StepOutcome.Skipped("The command's condition was not met"),
            StepOutcome.Warned(assertionFailed("Element not found")),
            StepOutcome.Failed(assertionFailed()),
        )

        // When
        outcomes.forEachIndexed { index, outcome ->
            listener.onStepStarted(stepStarted(index, commands[index].id, description = "Command $index"))
            listener.onStepFinished(stepFinished(index, outcome))
        }

        // Then
        assertThat(view.commands.map { it.status }).containsExactly(COMPLETED, SKIPPED, WARNED, FAILED).inOrder()
    }

    @Test
    fun `an optional command that did not pass leaves its message on the top-level command it is inside`() = runBlocking {
        // Given
        val inside = command("/commands/0/subcommands/0", "Tap on optional")
        val runFlow = command("/commands/0", "Run when visible", name = "runFlow", subcommands = listOf(inside))
        val listener = StepViewListener(flow(commands = listOf(runFlow)), device = null, view = view)

        // When
        listener.onStepStarted(stepStarted(0, runFlow.id, description = runFlow.description))
        listener.onStepStarted(stepStarted(1, inside.id, description = inside.description, parent = 0))
        listener.onStepFinished(stepFinished(1, StepOutcome.Warned(assertionFailed("Element not found: optional"))))
        listener.onStepFinished(stepFinished(0))

        // Then
        val row = view.commands.single()
        assertThat(row.insight).isEqualTo(Insight("Element not found: optional", Insight.Level.WARNING))
        assertThat(row.subCommands!!.single().status).isEqualTo(WARNED)
        assertThat(row.subCommands!!.single().insight.level).isEqualTo(Insight.Level.NONE)
    }

    @Test
    fun `what scripts print is shown on the top-level command, in the order the steps ended`() = runBlocking {
        // Given
        val first = command("/commands/0/subcommands/0", "Run first.js")
        val second = command("/commands/0/subcommands/1", "Run second.js")
        val runFlow = command("/commands/0", "Run scripts", name = "runFlow", subcommands = listOf(first, second))
        val listener = StepViewListener(flow(commands = listOf(runFlow)), device = null, view = view)

        // When
        listener.onStepStarted(stepStarted(0, runFlow.id))
        listener.onStepStarted(stepStarted(1, first.id, parent = 0))
        listener.onStepFinished(stepFinished(1, consoleOutput = listOf("one", "two")))
        listener.onStepStarted(stepStarted(2, second.id, parent = 0))
        listener.onStepFinished(stepFinished(2, consoleOutput = listOf("three")))
        listener.onStepFinished(stepFinished(0))

        // Then
        assertThat(view.commands.single().logMessages).containsExactly("one", "two", "three").inOrder()
        assertThat(view.commands.single().subCommands!!.flatMap { it.logMessages }).isEmpty()
    }

    @Test
    fun `a repeat's commands go back to pending for each new pass, and the repeat counts the passes that completed`() = runBlocking {
        // Given
        val scroll = command("/commands/0/subcommands/0", "Scroll")
        val check = command("/commands/0/subcommands/1", "Assert that \"End\" is visible")
        val repeat = command("/commands/0", "Repeat 2 times", name = "repeat", subcommands = listOf(scroll, check))
        val listener = StepViewListener(flow(commands = listOf(repeat)), device = null, view = view)
        fun row() = view.commands.single()

        // When: the first pass
        listener.onStepStarted(stepStarted(0, repeat.id, description = repeat.description))
        listener.onStepStarted(stepStarted(1, scroll.id, description = scroll.description, parent = 0))
        listener.onStepFinished(stepFinished(1))
        listener.onStepStarted(stepStarted(2, check.id, description = check.description, parent = 0))
        listener.onStepFinished(stepFinished(2))
        val afterFirstPass = row()

        // When: the second pass starts
        listener.onStepStarted(stepStarted(3, scroll.id, description = scroll.description, parent = 0))
        val inSecondPass = row()

        // When: the second pass and the repeat end
        listener.onStepFinished(stepFinished(3))
        listener.onStepStarted(stepStarted(4, check.id, description = check.description, parent = 0))
        listener.onStepFinished(stepFinished(4))
        listener.onStepFinished(stepFinished(0))

        // Then
        assertThat(afterFirstPass.numberOfRuns).isNull()
        assertThat(afterFirstPass.subCommands!!.map { it.status }).containsExactly(COMPLETED, COMPLETED).inOrder()
        assertThat(inSecondPass.numberOfRuns).isEqualTo(1)
        assertThat(inSecondPass.subCommands!!.map { it.status }).containsExactly(RUNNING, PENDING).inOrder()
        assertThat(row().numberOfRuns).isEqualTo(2)
        assertThat(row().status).isEqualTo(COMPLETED)
    }

    @Test
    fun `a repeat that fails in a pass counts only the passes before it`() = runBlocking {
        // Given
        val scroll = command("/commands/0/subcommands/0", "Scroll")
        val repeat = command("/commands/0", "Repeat 3 times", name = "repeat", subcommands = listOf(scroll))
        val listener = StepViewListener(flow(commands = listOf(repeat)), device = null, view = view)
        val failure = assertionFailed()

        // When
        listener.onStepStarted(stepStarted(0, repeat.id))
        listener.onStepStarted(stepStarted(1, scroll.id, parent = 0))
        listener.onStepFinished(stepFinished(1))
        listener.onStepStarted(stepStarted(2, scroll.id, parent = 0))
        listener.onStepFinished(stepFinished(2, StepOutcome.Failed(failure)))
        listener.onStepFinished(stepFinished(0, StepOutcome.Failed(failure)))

        // Then
        assertThat(view.commands.single().status).isEqualTo(FAILED)
        assertThat(view.commands.single().numberOfRuns).isEqualTo(1)
    }

    @Test
    fun `a retry says which attempt failed and why when the next attempt starts`() = runBlocking {
        // Given
        val tapOn = command("/commands/0/subcommands/0", "Tap on Flaky")
        val retry = command("/commands/0", "Retry 2 times", name = "retry", subcommands = listOf(tapOn))
        val listener = StepViewListener(flow(commands = listOf(retry)), device = null, view = view)

        // When
        listener.onStepStarted(stepStarted(0, retry.id))
        listener.onStepStarted(stepStarted(1, tapOn.id, parent = 0))
        listener.onStepFinished(stepFinished(1, StepOutcome.Failed(assertionFailed("Element not found: Flaky"))))
        val afterFailedAttempt = view.commands.single()
        listener.onStepStarted(stepStarted(2, tapOn.id, parent = 0))
        listener.onStepFinished(stepFinished(2))
        listener.onStepFinished(stepFinished(0))

        // Then
        assertThat(afterFailedAttempt.insight.level).isEqualTo(Insight.Level.NONE)
        assertThat(afterFailedAttempt.subCommands!!.single().status).isEqualTo(FAILED)
        assertThat(view.commands.single().insight).isEqualTo(
            Insight("Retrying the commands due to an error: Element not found: Flaky while execution (Attempt 1)", Insight.Level.WARNING),
        )
        assertThat(view.commands.single().status).isEqualTo(COMPLETED)
        assertThat(view.commands.single().numberOfRuns).isNull()
    }

    @Test
    fun `a flow that ends at a failed command prints the command's message and what to check`() = runBlocking {
        // Given
        val listener = StepViewListener(flow(commands = listOf(assert)), device = null, view = view)
        val failure = assertionFailed("Assertion is false: \"Hello\" is visible", detail = "Check the UI hierarchy")

        // When
        listener.onStepStarted(stepStarted(0, assert.id))
        listener.onStepFinished(stepFinished(0, StepOutcome.Failed(failure)))
        listener.onFlowFinished(flowFinished(failure))

        // Then
        assertThat(view.states.filterIsInstance<UiState.Error>()).isEmpty()
        assertThat(printed.toString()).contains("Assertion is false: \"Hello\" is visible")
        assertThat(printed.toString()).contains("Check the UI hierarchy")
    }

    @Test
    fun `a command that failed inside a retry is still printed when the flow passed`() = runBlocking {
        // Given
        val tapOn = command("/commands/0/subcommands/0", "Tap on Flaky")
        val retry = command("/commands/0", "Retry 2 times", name = "retry", subcommands = listOf(tapOn))
        val listener = StepViewListener(flow(commands = listOf(retry)), device = null, view = view)

        // When
        listener.onStepStarted(stepStarted(0, retry.id))
        listener.onStepStarted(stepStarted(1, tapOn.id, parent = 0))
        listener.onStepFinished(stepFinished(1, StepOutcome.Failed(assertionFailed("Element not found: Flaky"))))
        listener.onStepStarted(stepStarted(2, tapOn.id, parent = 0))
        listener.onStepFinished(stepFinished(2))
        listener.onStepFinished(stepFinished(0))
        listener.onFlowFinished(flowFinished())

        // Then
        assertThat(printed.toString()).contains("Element not found: Flaky")
    }

    @Test
    fun `a flow that ends at a script error shows the error and leaves the command as it was`() = runBlocking {
        // Given
        val listener = StepViewListener(flow(commands = listOf(tap)), device = null, view = view)
        val failure = scriptFailed("TypeError: Cannot read property 'foo' of undefined")

        // When
        listener.onStepStarted(stepStarted(0, tap.id))
        listener.onStepFinished(stepFinished(0, StepOutcome.Failed(failure)))
        val afterTheStep = view.commands.single().status
        listener.onFlowFinished(flowFinished(failure))

        // Then
        assertThat(afterTheStep).isEqualTo(RUNNING)
        assertThat(view.states.last()).isEqualTo(UiState.Error("TypeError: Cannot read property 'foo' of undefined"))
        assertThat(printed.toString()).isEmpty()
    }

    @Test
    fun `no error is shown for a device that has shut down`() = runBlocking {
        // Given
        val listener = StepViewListener(flow(commands = listOf(tap)), device = null, view = view, deviceIsGone = { true })
        val failure = DeviceUnavailable(FailureCodes.DEVICE_UNAVAILABLE, "The device went away")

        // When
        listener.onStepStarted(stepStarted(0, tap.id))
        listener.onStepFinished(stepFinished(0, StepOutcome.Failed(failure)))
        listener.onFlowFinished(flowFinished(failure))

        // Then
        assertThat(view.states.filterIsInstance<UiState.Error>()).isEmpty()
        assertThat(view.commands.single().status).isEqualTo(RUNNING)
    }

    @Test
    fun `an event for a command the flow does not have changes nothing`() = runBlocking {
        // Given
        val listener = StepViewListener(flow(commands = listOf(tap)), device = null, view = view)

        // When
        listener.showPending()
        listener.onStepStarted(stepStarted(0, "/commands/7"))
        listener.onStepFinished(stepFinished(0))

        // Then
        assertThat(view.states).hasSize(1)
        assertThat(view.commands.single()).isEqualTo(CommandRow(CommandStatus.PENDING, "Tap on \${BUTTON}"))
    }
}
