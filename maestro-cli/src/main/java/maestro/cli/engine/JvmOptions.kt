package maestro.cli.engine

/**
 * The JVM options a user sets in `JAVA_OPTS` and `MAESTRO_OPTS`.
 *
 * The start script used to give these to the one JVM there was. That JVM is now the client, so the script
 * leaves the variables alone and the client gives the options to the engine: a heap size or a debugger port is
 * meant for the JVM that runs flows, and two JVMs cannot listen on one port. The system properties among them
 * the client sets for itself too.
 *
 * Each variable is a single string. It is split here the way the script split it: as `xargs` does on Unix, and
 * as `java.exe` reads its command line on Windows.
 */
internal object JvmOptions {

    private val VARIABLES = listOf("JAVA_OPTS", "MAESTRO_OPTS")

    fun fromEnvironment(environment: Map<String, String>, windows: Boolean): List<String> =
        VARIABLES.flatMap { name ->
            val value = environment[name].orEmpty()
            if (windows) splitWindows(value) else splitUnix(value)
        }

    /**
     * The system properties among [options]: what each `-Dname=value` sets, the last of them for a name.
     *
     * These the client takes for itself as well ([takeSystemProperties]). The rest size a JVM or debug it, and
     * are for the one that runs flows.
     */
    fun systemProperties(options: List<String>): Map<String, String> =
        options.filter { it.startsWith("-D") && it.length > 2 && !it.startsWith("-D=") }.associate { option ->
            val property = option.removePrefix("-D")
            property.substringBefore("=") to property.substringAfter("=", "")
        }

    /**
     * Sets, in this JVM, the system properties that the user set in [environment].
     *
     * Where the home folder is, which proxy the network is reached through and which certificates are trusted
     * are said this way, and are said of the `maestro` command: the client keeps files in that home and talks
     * to Maestro Cloud through that proxy, as the engine does. It has to be called before anything reads them.
     * A property the JVM read as it started, such as the encoding of files, is past changing.
     */
    fun takeSystemProperties(
        environment: Map<String, String> = System.getenv(),
        windows: Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true),
    ) {
        systemProperties(fromEnvironment(environment, windows)).forEach { (name, value) -> System.setProperty(name, value) }
    }

    /** Blanks separate options; single quotes, double quotes and a backslash each keep what they cover as it is. */
    fun splitUnix(value: String): List<String> {
        val options = mutableListOf<String>()
        val option = StringBuilder()
        var quote: Char? = null
        var i = 0
        while (i < value.length) {
            val c = value[i]
            when {
                quote != null -> if (c == quote) quote = null else option.append(c)
                c == '\'' || c == '"' -> quote = c
                c == '\\' && i + 1 < value.length -> option.append(value[++i])
                c.isWhitespace() -> options.addAndClear(option)
                else -> option.append(c)
            }
            i++
        }
        options.addAndClear(option)
        return options
    }

    /**
     * Blanks separate options and double quotes keep them together. A backslash is an ordinary character, as
     * Windows paths need it to be, except in a run that ends at a double quote: there each pair stands for one
     * backslash, and one left over makes the quote a character of the option.
     */
    fun splitWindows(value: String): List<String> {
        val options = mutableListOf<String>()
        val option = StringBuilder()
        var quoted = false
        var i = 0
        while (i < value.length) {
            val c = value[i]
            when {
                c == '\\' -> {
                    val run = value.drop(i).takeWhile { it == '\\' }.length
                    val beforeQuote = value.getOrNull(i + run) == '"'
                    option.append("\\".repeat(if (beforeQuote) run / 2 else run))
                    i += run - 1
                    if (beforeQuote && run % 2 == 1) {
                        option.append('"')
                        i++
                    }
                }
                c == '"' -> quoted = !quoted
                (c == ' ' || c == '\t') && !quoted -> options.addAndClear(option)
                else -> option.append(c)
            }
            i++
        }
        options.addAndClear(option)
        return options
    }

    private fun MutableList<String>.addAndClear(option: StringBuilder) {
        if (option.isNotEmpty()) add(option.toString())
        option.clear()
    }
}
