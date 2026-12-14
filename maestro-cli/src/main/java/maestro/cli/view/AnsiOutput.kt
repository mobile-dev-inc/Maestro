package maestro.cli.view

import org.jline.jansi.Ansi
import org.jline.jansi.AnsiConsole
import org.jline.nativ.CLibrary
import org.jline.nativ.Kernel32
import org.jline.terminal.TerminalBuilder
import java.nio.charset.Charset

/** Whether what the client prints of its own is coloured. Help is picocli's, and is not decided here. */
internal object AnsiOutput {

    /** Whether output is coloured. It is taken to be until [enable] has decided, as it is in the engine. */
    var ansiEnabled = true
        private set

    private var decided = false

    /**
     * Colours the output if [asked] says so, which is what `--ansi` or `--no-ansi` said, and when neither was
     * given, if stdout is a terminal. It is the rule the engine has for what it prints.
     *
     * A run decides once: asked again, this does nothing.
     */
    fun enable(asked: Boolean?) {
        if (decided) return
        decided = true
        ansiEnabled = asked ?: isTerminal(1)
        Ansi.setEnabled(ansiEnabled)

        if (ansiEnabled) {
            // AnsiConsole creates an AnsiPrintStream using terminal.encoding() but its
            // underlying WriterOutputStream uses terminal.outputEncoding() (from the JVM's
            // stdout.encoding property, which on Windows is the OEM code page e.g. CP850).
            // When these differ (e.g. UTF-8 vs CP850 on Java 18+), multi-byte Unicode
            // characters like ║ (UTF-8: E2 95 91) are decoded as wrong CP850 glyphs.
            // Build the terminal explicitly with matching encodings to avoid this.
            val enc = Charset.defaultCharset()
            AnsiConsole.setTerminal(
                TerminalBuilder.builder()
                    .system(true)
                    .name("jansi")
                    .encoding(enc)
                    .stdoutEncoding(enc)
                    .stderrEncoding(enc)
                    .build()
            )
            AnsiConsole.systemInstall()
        }
    }

    /** Whether the standard stream [fd] is a terminal: 1 for stdout, 2 for stderr. */
    private fun isTerminal(fd: Int): Boolean {
        // CLibrary is POSIX-only; Windows uses Kernel32 instead.
        return try {
            if (System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
                Kernel32.isatty(fd) != 0
            } else {
                CLibrary.isatty(fd) != 0
            }
        } catch (_: Throwable) {
            System.console() != null
        }
    }
}
