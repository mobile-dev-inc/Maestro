package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import maestro.cli.engine.Engine
import maestro.cli.engine.Engines
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import picocli.CommandLine
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Runs `check-syntax` in front of the engine this build ships, which is what tells that the two agree on what
 * the client asks and the engine answers.
 */
class CheckSyntaxCommandTest {

    @TempDir
    lateinit var dir: Path

    private val engine = Engine.load(Paths.get(System.getProperty("maestro.engine2.dir")))

    @Test
    fun `the engine's report is printed as it is, and the exit code says how the check went`() {
        val clean = Files.writeString(dir.resolve("clean.yaml"), "appId: com.example.app\n---\n- launchApp\n").toString()
        val broken = Files.writeString(dir.resolve("broken.yaml"), "appId: com.example.app\n---\n- tapOn:\n    txt: Login\n").toString()

        val (cleanCode, cleanOut) = run(clean)
        assertThat(cleanCode).isEqualTo(0)
        assertThat(cleanOut).isEqualTo("Checked 1 file: 0 with errors, 0 errors.\n")

        val (brokenCode, brokenOut) = run(clean, broken)
        assertThat(brokenCode).isEqualTo(1)
        assertThat(brokenOut).contains("$broken:4:5: error: Unknown Property: txt [unknown-property]")
        assertThat(brokenOut).endsWith("Checked 2 files: 1 with errors, 1 error.\n")

        val (missingCode, missingOut) = run("--format", "json", clean, dir.resolve("nope.yaml").toString())
        assertThat(missingCode).isEqualTo(2)
        assertThat(missingOut).startsWith("{")
        assertThat(missingOut).contains("file does not exist")
    }

    private fun run(vararg arguments: String): Pair<Int, String> {
        val out = ByteArrayOutputStream()
        val previous = System.out
        System.setOut(PrintStream(out, true))
        try {
            val exitCode = CommandLine(CheckSyntaxCommand(Engines(engine))).setCaseInsensitiveEnumValuesAllowed(true).execute(*arguments)
            return exitCode to out.toString()
        } finally {
            System.setOut(previous)
        }
    }
}
