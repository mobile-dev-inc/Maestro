package maestro.cli.runner.resultview

import com.google.common.truth.Truth.assertThat
import maestro.orchestra.debug.CommandStatus
import maestro.utils.Insight
import org.jline.jansi.Ansi
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.time.Instant
import java.util.Base64

class AnsiResultViewTest {

    private lateinit var originalOut: PrintStream
    private lateinit var output: ByteArrayOutputStream
    private var ansiWasEnabled = true

    @BeforeEach
    fun setUp() {
        originalOut = System.out
        output = ByteArrayOutputStream()
        System.setOut(PrintStream(output))
        ansiWasEnabled = Ansi.isEnabled()
    }

    @AfterEach
    fun tearDown() {
        System.setOut(originalOut)
        Ansi.setEnabled(ansiWasEnabled)
    }

    private fun assertState(status: CommandStatus) = UiState.Running(
        flowName = "main.yml",
        commands = listOf(CommandRow(status = status, description = "Assert that \"hello\" is visible"))
    )

    /** The last screen the view rendered, without the cursor movements around it. */
    private fun lastScreen(frameRecorder: FrameRecorder) = frameRecorder.screens().last().replace(Regex("\u001B\\[[0-9;]*[A-Za-z]"), "")

    private fun FrameRecorder.screens() = getFrames(startedAt = Instant.EPOCH).map { String(Base64.getDecoder().decode(it.content), Charsets.UTF_8) }

    @Test
    fun `records each screen it renders`() {
        // Given
        val frameRecorder = FrameRecorder()
        val resultView = AnsiResultView(frameRecorder = frameRecorder)

        // When
        resultView.setState(assertState(CommandStatus.RUNNING))
        resultView.setState(assertState(CommandStatus.RUNNING))
        resultView.setState(assertState(CommandStatus.COMPLETED))

        // Then
        val screens = frameRecorder.screens()
        assertThat(screens).hasSize(3)
        assertThat(screens.last()).contains("Assert that")
    }

    @Test
    fun `records without printing when not printing to the terminal`() {
        // Given
        val frameRecorder = FrameRecorder()
        val resultView = AnsiResultView(frameRecorder = frameRecorder, printToTerminal = false)

        // When
        resultView.setState(assertState(CommandStatus.RUNNING))
        resultView.setState(assertState(CommandStatus.COMPLETED))

        // Then
        assertThat(output.toString(Charsets.UTF_8)).isEmpty()
        assertThat(frameRecorder.screens()).hasSize(2)
    }

    @Test
    fun `records the status board when ANSI is disabled`() {
        // Given
        Ansi.setEnabled(false)
        val frameRecorder = FrameRecorder()
        val resultView = AnsiResultView(frameRecorder = frameRecorder, printToTerminal = false)

        // When
        resultView.setState(assertState(CommandStatus.COMPLETED))

        // Then
        val screen = frameRecorder.screens().single()
        assertThat(screen).contains("✅")
        assertThat(screen).contains("Assert that")
    }

    @Test
    fun `shows what a command is, how it ended, and what is known about it`() {
        // Given
        Ansi.setEnabled(false)
        val frameRecorder = FrameRecorder()
        val resultView = AnsiResultView(frameRecorder = frameRecorder, printToTerminal = false, useEmojis = false)

        // When
        resultView.setState(
            UiState.Running(
                flowName = "main",
                commands = listOf(
                    CommandRow(CommandStatus.COMPLETED, "Launch app"),
                    CommandRow(CommandStatus.SKIPPED, "Run when visible", subCommands = listOf(CommandRow(CommandStatus.PENDING, "Never shown"))),
                    CommandRow(
                        status = CommandStatus.WARNED,
                        description = "Tap on optional",
                        insight = Insight("Element not found", Insight.Level.WARNING),
                    ),
                    CommandRow(CommandStatus.COMPLETED, "Repeat 2 times", numberOfRuns = 2, subCommands = emptyList()),
                    CommandRow(CommandStatus.COMPLETED, "Run script", logMessages = listOf("printed by the script")),
                ),
            ),
        )

        // Then
        val screen = lastScreen(frameRecorder)
        assertThat(screen).contains(" ║  > Flow: main\n")
        assertThat(screen).contains(" ║    +   Launch app\n")
        assertThat(screen).contains(" ║    -   Run when visible (skipped)\n")
        assertThat(screen).doesNotContain("Never shown")
        assertThat(screen).contains(" ║    !   Tap on optional (warned)\n")
        assertThat(screen).contains("Warning:\n")
        assertThat(screen).contains("Element not found\n")
        assertThat(screen).contains(" ║    +   Repeat 2 times (completed 2 times)\n")
        assertThat(screen).contains("Log messages:\n")
        assertThat(screen).contains("printed by the script\n")
    }

    @Test
    fun `shows the commands inside a command only while it runs or after it failed`() {
        // Given
        Ansi.setEnabled(false)
        val frameRecorder = FrameRecorder()
        val resultView = AnsiResultView(frameRecorder = frameRecorder, printToTerminal = false, useEmojis = false)
        fun state(status: CommandStatus) = UiState.Running(
            flowName = "main",
            commands = listOf(
                CommandRow(status, "Run sub.yaml", subCommands = listOf(CommandRow(CommandStatus.COMPLETED, "Inside the subflow"))),
            ),
        )

        // When
        resultView.setState(state(CommandStatus.RUNNING))
        val whileRunning = lastScreen(frameRecorder)
        resultView.setState(state(CommandStatus.FAILED))
        val afterFailing = lastScreen(frameRecorder)
        resultView.setState(state(CommandStatus.COMPLETED))
        val afterPassing = lastScreen(frameRecorder)

        // Then
        assertThat(whileRunning).contains(" ║      +   Inside the subflow\n")
        assertThat(afterFailing).contains(" ║      +   Inside the subflow\n")
        assertThat(afterPassing).doesNotContain("Inside the subflow")
    }

    @Test
    fun `shows an error in place of the commands`() {
        // Given
        Ansi.setEnabled(false)
        val frameRecorder = FrameRecorder()
        val resultView = AnsiResultView(frameRecorder = frameRecorder, printToTerminal = false)

        // When
        resultView.setState(assertState(CommandStatus.RUNNING))
        resultView.setState(UiState.Error("The device went away"))

        // Then
        assertThat(lastScreen(frameRecorder)).isEqualTo("The device went away\n")
    }
}
