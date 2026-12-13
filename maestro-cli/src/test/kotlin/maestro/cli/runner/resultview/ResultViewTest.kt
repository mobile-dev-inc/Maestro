package maestro.cli.runner.resultview

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import maestro.cli.engine.FlowRun
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.time.Instant
import java.util.Base64

/** What the two views print of a flow, given what an engine says of it as it runs. */
class ResultViewTest {

    private val flow = """
        {"name":"Checkout",
         "on_start":[{"id":"1","text":"Run script"}],
         "commands":[
           {"id":"2","text":"Apply configuration","hidden":true},
           {"id":"3","text":"Tap on ${'$'}{label}"},
           {"id":"4","text":"Run flow when ${'$'}{ready} is true","commands":[
             {"id":"5","text":"Apply configuration","hidden":true},
             {"id":"6","text":"Press back"}]},
           {"id":"7","text":"Repeat 2 times","commands":[{"id":"8","text":"Scroll"}]},
           {"id":"9","text":"Assert that (Optional) Sale is visible"},
           {"id":"10","text":"Run flow","commands":[]}],
         "on_complete":[{"id":"11","text":"Stop app"}]}
    """

    /** What the engine says as the flow above runs, and passes. */
    private val passing = listOf(
        """{"id":"1","status":"running"}""",
        """{"id":"1","status":"completed"}""",
        """{"id":"2","status":"running"}""",
        """{"id":"2","status":"completed"}""",
        """{"id":"3","status":"running"}""",
        """{"id":"3","text":"Tap on Pay","logs":["paying"]}""",
        """{"id":"3","status":"completed"}""",
        """{"id":"4","status":"running"}""",
        """{"id":"4","text":"Run flow when true is true"}""",
        """{"id":"5","status":"running"}""",
        """{"id":"5","status":"completed"}""",
        """{"id":"6","status":"running"}""",
        """{"id":"6","status":"completed"}""",
        """{"id":"4","status":"completed"}""",
        """{"id":"7","status":"running"}""",
        """{"id":"8","status":"running"}""",
        """{"id":"8","status":"completed"}""",
        """{"id":"7","runs":1}""",
        """{"id":"8","status":"pending"}""",
        """{"id":"8","status":"running"}""",
        """{"id":"8","status":"completed"}""",
        """{"id":"7","runs":2}""",
        """{"id":"7","status":"completed"}""",
        """{"id":"9","status":"running"}""",
        """{"id":"9","insight":{"level":"warning","message":"Sale is not visible"}}""",
        """{"id":"9","status":"warned"}""",
        """{"id":"10","status":"running"}""",
        """{"id":"10","status":"skipped"}""",
        """{"id":"11","status":"running"}""",
        """{"id":"11","status":"completed"}""",
    )

    @Test
    fun `output that cannot be drawn over gets each thing once, as it happens`() {
        val printed = printed { show(PlainTextResultView(), passing) }

        // The headings come first, as the flow starts with nothing run yet. A command is printed as it was
        // described when it started, and one that runs others as it is described when it ends.
        assertThat(printed).isEqualTo(
            """
            Running on Fake Phone
              > On Flow Start
             > Flow Checkout
              > On Flow Complete
            Run script... COMPLETED
            Tap on ${'$'}{label}... COMPLETED
            Run flow when ${'$'}{ready} is true...
              Press back... COMPLETED
            Run flow when true is true... COMPLETED
            Repeat 2 times...
              Scroll... COMPLETED
            Repeat 2 times... COMPLETED
            Assert that (Optional) Sale is visible... WARNED


             Warning: Sale is not visible
            Run flow...
            Run flow... SKIPPED
            Stop app... COMPLETED

            """.trimIndent()
        )
    }

    @Test
    fun `output that can be drawn over gets the whole flow each time, as it now is`() {
        val frames = frames(printed { show(AnsiResultView(), passing) })

        assertThat(frames.first()).isEqualTo(
            """
            Running on Fake Phone

             ║
             ║  > On Flow Start
             ║
             ║    🔲   Run script
             ║
             ║  > Flow: Checkout
             ║
             ║    🔲   Tap on ${'$'}{label}
             ║    🔲   Run flow when ${'$'}{ready} is true
             ║    🔲   Repeat 2 times
             ║    🔲   Assert that (Optional) Sale is visible
             ║    🔲   Run flow
             ║
             ║
             ║  > On Flow Complete
             ║
             ║    🔲   Stop app
            """.trimIndent()
        )
        assertThat(frames.last()).isEqualTo(
            """
            Running on Fake Phone

             ║
             ║  > On Flow Start
             ║
             ║    ✅   Run script
             ║
             ║  > Flow: Checkout
             ║
             ║    ✅   Tap on Pay
             ║         Log messages:
             ║           paying
             ║    ✅   Run flow when true is true
             ║    ✅   Repeat 2 times (completed 2 times)
             ║    ⚠️   Assert that (Optional) Sale is visible (warned)
             ║         Warning:
             ║           Sale is not visible
             ║    ⚪️   Run flow (skipped)
             ║
             ║
             ║  > On Flow Complete
             ║
             ║    ✅   Stop app
            """.trimIndent()
        )
    }

    @Test
    fun `what a command runs is drawn while it runs and where it failed, from the first that is shown`() {
        val whileHidden = frames(printed { show(AnsiResultView(), passing.take(passing.indexOf("""{"id":"5","status":"running"}""") + 1)) }).last()
        assertThat(whileHidden).contains(" ║    ⏳   Run flow when true is true\n ║    🔲   Repeat 2 times")

        val whileShown = frames(printed { show(AnsiResultView(), passing.take(passing.indexOf("""{"id":"6","status":"running"}""") + 1)) }).last()
        assertThat(whileShown).contains(" ║    ⏳   Run flow when true is true\n ║      ⏳   Press back\n ║    🔲   Repeat 2 times")

        val failed = passing.take(passing.indexOf("""{"id":"6","status":"running"}""") + 1) +
            listOf("""{"id":"6","status":"failed"}""", """{"id":"4","status":"failed"}""")
        assertThat(frames(printed { show(AnsiResultView(), failed) }).last())
            .contains(" ║    ❌   Run flow when true is true\n ║      ❌   Press back\n ║    🔲   Repeat 2 times")
    }

    @Test
    fun `an insight that no longer holds is no longer shown`() {
        val updates = listOf(
            """{"id":"3","status":"running"}""",
            """{"id":"3","insight":{"level":"info","message":"Waiting for the screen to settle"}}""",
        )
        assertThat(frames(printed { show(AnsiResultView(), updates) }).last())
            .contains(" ║    ⏳   Tap on ${'$'}{label}\n ║         Info:\n ║           Waiting for the screen to settle\n")

        val gone = updates + """{"id":"3","insight":{"level":"none","message":""}}"""
        assertThat(frames(printed { show(AnsiResultView(), gone) }).last()).doesNotContain("Info:")
    }

    @Test
    fun `a flow that could not go on is told of in the place of its commands`() {
        val printed = printed {
            val view = AnsiResultView()
            view.setState(UiState.Running(progress()))
            view.setState(UiState.Error("TypeError: no such thing"))
        }

        assertThat(frames(printed).last()).isEqualTo("TypeError: no such thing")

        assertThat(printed { PlainTextResultView().setState(UiState.Error("TypeError: no such thing")) }).isEqualTo("TypeError: no such thing\n")
    }

    @Test
    fun `what is said about a command the flow was not listed with changes nothing`() {
        val progress = progress()

        assertThat(progress.update(update("""{"id":"12","text":"Define variables","hidden":true,"status":"running"}"""))).isFalse()
        assertThat(progress.update(update("""{"id":"3","status":"running"}"""))).isTrue()
        assertThat(progress.commands[1].status).isEqualTo(FlowRun.Status.RUNNING)
    }

    private fun progress() = FlowProgress(FlowRun.flow(Json.parseToJsonElement(flow).jsonObject), "Fake Phone")

    @Test
    fun `each screen that is drawn is kept for a video, where one is made`() {
        val recorder = FrameRecorder()

        val printed = printed { show(AnsiResultView(frameRecorder = recorder), passing.take(3)) }

        // The flow as it starts, and each time the engine said something of one of its commands.
        val screens = recorder.screens()
        assertThat(screens).hasSize(4)
        assertThat(screens.last()).contains("Run script")
        // What is kept is what was drawn.
        screens.forEach { assertThat(printed).contains(it) }
    }

    @Test
    fun `a view that draws for the video only prints nothing`() {
        val recorder = FrameRecorder()

        val printed = printed { show(AnsiResultView(frameRecorder = recorder, printToTerminal = false), passing) }

        assertThat(printed).isEmpty()
        // The commands as a terminal that can be drawn over shows them, whatever this one can do.
        assertThat(recorder.screens().last()).contains("✅")
        assertThat(recorder.screens().last()).contains("Tap on Pay")
    }

    private fun FrameRecorder.screens(): List<String> =
        getFrames(startedAt = Instant.EPOCH).map { String(Base64.getDecoder().decode(it.content), Charsets.UTF_8) }

    private fun update(json: String) = FlowRun.update(Json.parseToJsonElement(json).jsonObject)!!

    /** Shows the flow as it starts, and again each time the engine says something of it. */
    private fun show(view: ResultView, updates: List<String>) {
        val progress = progress()
        view.setState(UiState.Running(progress))
        updates.forEach { if (progress.update(update(it))) view.setState(UiState.Running(progress)) }
    }

    private fun printed(print: () -> Unit): String {
        val out = ByteArrayOutputStream()
        val before = System.out
        System.setOut(PrintStream(out, true, "UTF-8"))
        try {
            print()
        } finally {
            System.setOut(before)
        }
        return out.toString("UTF-8").replace("\r\n", "\n")
    }

    /**
     * The frames a view drew, without the codes that put each where the one before it was, and without the
     * blanks that wipe the one before it.
     */
    private fun frames(printed: String): List<String> =
        printed.replace(Regex("\u001B\\[[0-9;]*[A-Za-z]"), "")
            .split(Regex("\n(?=Running on |TypeError)"))
            .map { frame -> frame.lines().map { it.trimEnd() }.joinToString("\n").trim('\n') }
            .filter { it.isNotEmpty() }
}
