package maestro.cli.engine

/**
 * Quoting for the arguments the client passes to the engine's `java.exe`.
 *
 * A Windows process is given one command-line string and splits it itself. `ProcessBuilder` builds that string
 * and puts quotes around an argument that contains a space, but does nothing else, and two things go wrong.
 * A double quote inside an argument is passed as it is, so `{"a":1}` arrives as `{a:1}`. And `java.exe` expands
 * an unquoted `*` or `?` into file names, so a pattern the user quoted to keep it literal, and which reached
 * the client that way, would be expanded on its way to the engine.
 *
 * Every argument the client holds is already in its final form, so each is passed on literally: one made of
 * anything but plain characters is quoted here, and `ProcessBuilder` leaves an argument alone when it starts
 * and ends with a quote.
 */
internal object WindowsArguments {

    fun quote(argument: String): String {
        if (argument.isNotEmpty() && argument.all(::isPlain)) return argument

        // Backslashes are ordinary characters except in a run that ends at a quote, where they count in pairs.
        // So a run before a quote of the argument is doubled, and the quote takes one more to be a character.
        val body = argument.trimEnd('\\')
        val quoted = StringBuilder("\"")
        var backslashes = 0
        for (c in body) {
            if (c == '\\') {
                backslashes++
                continue
            }
            quoted.append("\\".repeat(if (c == '"') backslashes * 2 + 1 else backslashes)).append(c)
            backslashes = 0
        }
        quoted.append('"')

        // Backslashes that end the argument would sit before the closing quote and need doubling too, but the
        // first Java 17 releases do not take a string ending in \" as quoted, and quote it a second time. They
        // go after the closing quote instead, doubled and followed by an empty pair of quotes, which adds
        // nothing to the argument.
        val trailing = argument.length - body.length
        if (trailing > 0) quoted.append("\\".repeat(trailing * 2)).append("\"\"")
        return quoted.toString()
    }

    private fun isPlain(c: Char): Boolean = c.isLetterOrDigit() || c in "-_./\\:=,+@"
}
