package maestro.flowexecutor.maestro3.loader

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.maestro3.commands.ElementSelector
import maestro.flowexecutor.maestro3.commands.MentioningFile
import maestro.flowexecutor.maestro3.commands.ScriptSyntax
import maestro.flowexecutor.maestro3.commands.SourceLocation
import maestro.flowexecutor.maestro3.commands.TextType
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path

/** What holds a field decoder to the keys declared for the place it decodes. */
class KeyDeclarationsTest {

    /** No command does this, so the case makes a place of its own whose decoder reaches for the header's `appId`. */
    @Test
    fun `a decoder refuses a key that another place declares`() {
        val file = Path.of("flow.yaml")
        val nothingWritten = PositionedList(emptyList(), SourceLocation(file, 1, 1), endLine = 1)
        val decoding = Decoding(file, ScriptSyntax { null }, object : MentioningFile {})
        val decoders = FieldDecoders(decoding, "`borrower`", Borrower, entries = emptyList(), at = nothingWritten)

        assertThat(decoders.text(Borrower.own)).isNull()
        val refused = assertThrows<IllegalArgumentException> { decoders.text(HeaderKeys.appId) }

        assertThat(refused).hasMessageThat().contains("appId")
    }

    /** A place with one key of its own. */
    private object Borrower : KeySet() {
        val own = TextKey(this, "own", TextType, ElementSelector::text)
    }
}
