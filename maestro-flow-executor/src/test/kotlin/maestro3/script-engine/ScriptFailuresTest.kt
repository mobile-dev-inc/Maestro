package maestro.flowexecutor.maestro3.scriptengine

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.maestro3.commands.MentioningFile
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.ScriptValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CancellationException

/**
 * Which throws are a script's failure and which are not, and the check that tells text that is not a script.
 *
 * A script that throws is a `ScriptFailed`, and that is held where each kind of script error has its case
 * (`ScriptValuesTest`, `SandboxTest`, `HttpApiTest`). Here is the other side: what the engine's own side throws
 * is not the script's, and leaves the evaluation as a throw for whoever executes the step to name.
 *
 * The read function is the one piece of the executor's code a script can reach, so it stands for that side.
 */
class ScriptFailuresTest {

    @Test
    fun `an exception from the read function leaves the evaluation as thrown`() {
        val scripts = GraalScripts(proxy = null, platform = null) { _, _ -> error("the read function is broken") }

        val thrown = scripts.use { assertThrows<IllegalStateException> { it.evaluate(UPLOAD, scope()) } }

        assertThat(thrown).hasMessageThat().isEqualTo("the read function is broken")
    }

    @Test
    fun `a cancellation thrown in the read function is thrown on`() {
        val scripts =
            GraalScripts(proxy = null, platform = null) { _, _ -> throw CancellationException("cancelled while reading") }

        val thrown = scripts.use { assertThrows<CancellationException> { it.evaluate(UPLOAD, scope()) } }

        assertThat(thrown).hasMessageThat().isEqualTo("cancelled while reading")
    }

    /** A script can catch what the read function throws. A cancellation is not the script's to keep. */
    @Test
    fun `a cancellation the script catches is still thrown on`() {
        val scripts =
            GraalScripts(proxy = null, platform = null) { _, _ -> throw CancellationException("cancelled while reading") }

        val thrown = scripts.use {
            assertThrows<CancellationException> { it.evaluate("try { $UPLOAD } catch (caught) {}; 1", scope()) }
        }

        assertThat(thrown).hasMessageThat().isEqualTo("cancelled while reading")
    }

    /** The check executes nothing: the text that parses would leave a mark in `output` if it were executed. */
    @Test
    fun `text that does not parse has a syntax error, and text that parses has none and is not executed`() {
        GraalScripts(proxy = null, platform = null) { _, _ -> null }.use { scripts ->
            val parses = scripts.syntaxError("output.executed = true")
            val doesNotParse = scripts.syntaxError("1 +")

            assertThat(parses).isNull()
            assertThat(doesNotParse).contains("SyntaxError")
            assertThat(scripts.evaluate("typeof output.executed", scope()))
                .isEqualTo(ScriptOutcome.Returned(ScriptValue.Text("undefined"), console = emptyList()))
        }
    }

    private fun scope() = ScriptScope(env = emptyMap(), mentioningFile = object : MentioningFile {})

    private companion object {
        /** A script that uploads a file, so the engine asks the read function for it. Nothing is sent. */
        const val UPLOAD = """http.post("http://flows.invalid/things", {multipartForm: {data: {filePath: "data.txt"}}})"""
    }
}
