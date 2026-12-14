package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class WindowsArgumentsTest {

    @Test
    fun `leaves plain arguments as they are`() {
        listOf("test", "flow.yaml", "--device=emulator-5554", """C:\flows\login.yaml""", "-Xmx4g", """C:\flows\""").forEach {
            assertThat(WindowsArguments.quote(it)).isEqualTo(it)
        }
    }

    @Test
    fun `quotes an empty argument, which would otherwise vanish`() {
        assertThat(WindowsArguments.quote("")).isEqualTo("\"\"")
    }

    @Test
    fun `quotes an argument with a blank in it`() {
        assertThat(WindowsArguments.quote("my flow.yaml")).isEqualTo("\"my flow.yaml\"")
    }

    @Test
    fun `quotes a wildcard, so that java does not expand it`() {
        assertThat(WindowsArguments.quote("*.yaml")).isEqualTo("\"*.yaml\"")
        assertThat(WindowsArguments.quote("flow?.yaml")).isEqualTo("\"flow?.yaml\"")
    }

    @Test
    fun `escapes a double quote`() {
        assertThat(WindowsArguments.quote("""{"a":1}""")).isEqualTo(""""{\"a\":1}"""")
    }

    @Test
    fun `doubles the backslashes before a double quote`() {
        assertThat(WindowsArguments.quote("""a\"b""")).isEqualTo(""""a\\\"b"""")
        assertThat(WindowsArguments.quote("""a\\"b""")).isEqualTo(""""a\\\\\"b"""")
    }

    @Test
    fun `leaves other backslashes single`() {
        assertThat(WindowsArguments.quote("""C:\my flows\login.yaml""")).isEqualTo(""""C:\my flows\login.yaml"""")
    }

    @Test
    fun `moves backslashes that end the argument outside the quotes`() {
        assertThat(WindowsArguments.quote("""C:\my flows\""")).isEqualTo(""""C:\my flows"\\""""")
        assertThat(WindowsArguments.quote("""a b\\""")).isEqualTo(""""a b"\\\\""""")
    }

    @Test
    fun `what it writes is taken by ProcessBuilder as quoted already`() {
        ARGUMENTS.map(WindowsArguments::quote).filter { it.any(Char::isWhitespace) }.forEach {
            assertThat(it.length).isAtLeast(2)
            assertThat(it).startsWith("\"")
            assertThat(it).endsWith("\"")
            assertThat(it).doesNotContainMatch("""\\"$""")
        }
    }

    @Test
    fun `java reads back every argument as it was, and expands none`() {
        val commandLine = ARGUMENTS.joinToString(" ", transform = WindowsArguments::quote)

        val read = javaExeReads(commandLine)

        assertThat(read.map { it.text }).containsExactlyElementsIn(ARGUMENTS).inOrder()
        assertThat(read.filter { it.expandable }).isEmpty()
    }

    private class Argument(val text: String, val expandable: Boolean)

    /**
     * Splits a command line as the `java` launcher on Windows does. Blanks separate arguments outside quotes.
     * A run of backslashes that ends at a quote stands for half as many, and an odd one makes the quote a
     * character; anywhere else backslashes are themselves. A quote straight after a closing quote is a
     * character too, and opens a quoted part again. A `*` or `?` outside quotes marks the argument for
     * expansion into file names.
     */
    private fun javaExeReads(commandLine: String): List<Argument> {
        val arguments = mutableListOf<Argument>()
        val text = StringBuilder()
        var started = false
        var quoted = false
        var expandable = false
        var backslashes = 0
        var previous = ' '

        fun end() {
            if (started) arguments += Argument(text.toString(), expandable)
            text.clear()
            started = false
            expandable = false
        }

        for (c in commandLine) {
            if (c == '\\') {
                backslashes++
                started = true
            } else {
                val closingQuoteJustBefore = previous == '"' && !quoted
                text.append("\\".repeat(if (c == '"') backslashes / 2 else backslashes))
                when {
                    c == '"' && backslashes % 2 == 1 -> text.append('"')
                    c == '"' && backslashes == 0 && closingQuoteJustBefore -> {
                        text.append('"')
                        quoted = true
                    }
                    c == '"' -> {
                        quoted = !quoted
                        started = true
                    }
                    (c == ' ' || c == '\t') && !quoted -> end()
                    else -> {
                        if ((c == '*' || c == '?') && !quoted) expandable = true
                        text.append(c)
                        started = true
                    }
                }
                backslashes = 0
            }
            previous = c
        }
        text.append("\\".repeat(backslashes))
        end()
        return arguments
    }

    private companion object {
        val ARGUMENTS = listOf(
            "test",
            "",
            "my flow.yaml",
            "tab\there",
            "line\nbreak",
            """{"a":1}""",
            """{"a": "b c"}""",
            "\"",
            "\"\"",
            "\"quoted\"",
            """ends with a quote"""",
            """a\"b""",
            """a\\"b c""",
            """\\"""",
            "*.yaml",
            "flow?.yaml",
            """C:\flows\*""",
            """C:\flows\""",
            """C:\my flows\""",
            """C:\my flows\\""",
            """*\""",
            """ \""",
            """"\""",
            """say "hi"\""",
            "-e",
            "NAME=O'Brien & sons | 100% <ok> ^",
            "--flag=x y",
        )
    }
}
