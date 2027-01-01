package maestro.cli.runner.resultview

import com.google.common.truth.Truth.assertThat
import maestro.orchestra.debug.CommandStatus
import maestro.utils.Insight
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class PlainTextResultViewTest {

    private lateinit var outputStream: ByteArrayOutputStream
    private lateinit var originalOut: PrintStream

    @BeforeEach
    fun setUp() {
        outputStream = ByteArrayOutputStream()
        originalOut = System.out
        System.setOut(PrintStream(outputStream))
    }

    @AfterEach
    fun tearDown() {
        System.setOut(originalOut)
    }

    private fun getOutput(): String = outputStream.toString()

    private fun assertVisible(text: String, status: CommandStatus = CommandStatus.COMPLETED) =
        CommandRow(status = status, description = "Assert that \"$text\" is visible")

    private fun runFlow(file: String, vararg commands: CommandRow, status: CommandStatus = CommandStatus.COMPLETED) =
        CommandRow(status = status, description = "Run $file", subCommands = commands.toList())

    /**
     * This test verifies that deeply nested runFlow commands are all printed correctly.
     *
     * Bug description: When using nested complex runFlow inside runFlow (and even deeper),
     * the --no-ansi option fails to keep track and stops printing. It gets out of sync.
     *
     * Example structure that was failing:
     * main.yml:
     *   - runFlow: open_app.yml        <- printed fine
     *   - runFlow: login_to_app.yml    <- printed fine
     *   - runFlow: tests.yml           <- this flow and everything in it were NOT being printed
     *
     * Where tests.yml contains:
     *   - runFlow: test1.yml
     *   - runFlow: test2.yml
     *
     * And login_to_app.yml contains a conditional runFlow.
     *
     * The fix ensures unique keys are generated for each nested command by using
     * hierarchical prefixes (e.g., "main:0:sub:0:sub:0") instead of flat indices.
     */
    @Test
    fun `nested runFlow commands should all be printed correctly`() {
        // Given
        val resultView = PlainTextResultView()
        val state = UiState.Running(
            flowName = "main.yml",
            commands = listOf(
                runFlow("open_app.yml", assertVisible("hello")),
                runFlow("login_to_app.yml", runFlow("when name@example.com is visible", assertVisible("hello"))),
                // This was the flow that wasn't being printed
                runFlow(
                    "tests.yml",
                    runFlow("test1.yml", assertVisible("hello")),
                    runFlow("test2.yml", assertVisible("hello")),
                ),
            )
        )

        // When
        resultView.setState(state)

        // Then
        val output = getOutput()
        assertThat(output).contains("Run open_app.yml")
        assertThat(output).contains("Run login_to_app.yml")
        assertThat(output).contains("Run tests.yml")
        assertThat(output).contains("Run test1.yml")
        assertThat(output).contains("Run test2.yml")

        // Every nested flow's assertVisible is printed too
        val assertCount = output.split("Assert that").size - 1
        assertThat(assertCount).isAtLeast(3)
    }

    @Test
    fun `multiple calls with same nested structure should not duplicate output`() {
        // Given
        val resultView = PlainTextResultView()
        val state = UiState.Running(
            flowName = "main.yml",
            commands = listOf(runFlow("test.yml", assertVisible("hello")))
        )

        // When - call setState multiple times (simulating UI updates)
        resultView.setState(state)
        resultView.setState(state)
        resultView.setState(state)

        // Then - printed once despite multiple setState calls
        val output = getOutput()
        val flowNameCount = output.split("Flow main.yml").size - 1
        assertThat(flowNameCount).isEqualTo(1)

        val runTestCount = output.split("Run test.yml").size - 1
        assertThat(runTestCount).isEqualTo(2)  // Once for start, once for complete
    }

    @Test
    fun `three levels of nested runFlow should all print`() {
        // Given
        val resultView = PlainTextResultView()
        val state = UiState.Running(
            flowName = "main.yml",
            commands = listOf(runFlow("level1.yml", runFlow("level2.yml", assertVisible("deep"))))
        )

        // When
        resultView.setState(state)

        // Then
        val output = getOutput()
        assertThat(output).contains("Run level1.yml")
        assertThat(output).contains("Run level2.yml")
        assertThat(output).contains("Assert that")
    }

    @Test
    fun `a command is printed when it starts and its status is added when it ends`() {
        // Given
        val resultView = PlainTextResultView()
        fun state(status: CommandStatus) = UiState.Running(flowName = "main", commands = listOf(assertVisible("hello", status)))

        // When
        resultView.setState(state(CommandStatus.PENDING))
        resultView.setState(state(CommandStatus.RUNNING))
        val whileRunning = getOutput()
        resultView.setState(state(CommandStatus.FAILED))

        // Then
        assertThat(whileRunning).isEqualTo(" > Flow main\nAssert that \"hello\" is visible...")
        assertThat(getOutput()).isEqualTo(" > Flow main\nAssert that \"hello\" is visible... FAILED\n")
    }

    @Test
    fun `a command that holds others is printed around them, with its hooks under their own headings`() {
        // Given
        val resultView = PlainTextResultView()
        val state = UiState.Running(
            flowName = "main",
            commands = listOf(
                CommandRow(
                    status = CommandStatus.COMPLETED,
                    description = "Run sub.yaml",
                    subOnStartCommands = listOf(assertVisible("before")),
                    subCommands = listOf(assertVisible("inside")),
                    subOnCompleteCommands = listOf(assertVisible("after")),
                ),
            ),
        )

        // When
        resultView.setState(state)

        // Then
        assertThat(getOutput()).isEqualTo(
            """
            | > Flow main
            |Run sub.yaml...
            |  > On Flow Start
            |  Assert that "before" is visible... COMPLETED
            |  Assert that "inside" is visible... COMPLETED
            |  > On Flow Complete
            |  Assert that "after" is visible... COMPLETED
            |Run sub.yaml... COMPLETED
            |
            """.trimMargin()
        )
    }

    @Test
    fun `a warning is printed under the command it belongs to`() {
        // Given
        val resultView = PlainTextResultView()
        val state = UiState.Running(
            flowName = "main",
            commands = listOf(
                assertVisible("hello", CommandStatus.WARNED).copy(insight = Insight("Element not found", Insight.Level.WARNING)),
            ),
        )

        // When
        resultView.setState(state)

        // Then
        assertThat(getOutput()).contains("... WARNED\n")
        assertThat(getOutput()).contains("Warning: Element not found")
    }

    @Test
    fun `an error is printed as it is`() {
        // Given
        val resultView = PlainTextResultView()

        // When
        resultView.setState(UiState.Error("The device went away"))

        // Then
        assertThat(getOutput()).isEqualTo("The device went away\n")
    }
}
