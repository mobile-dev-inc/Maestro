package maestro.cli.runner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

class TestOutputTest {

    @TempDir
    lateinit var dir: Path

    private val now = LocalDateTime.of(2026, 3, 9, 14, 5, 7)

    private fun output(debugOutput: String? = null, flatten: Boolean = false) =
        TestOutput(debugOutput, flatten, now, stateHome = dir.resolve("state"), home = dir.resolve("home").toString())

    @Test
    fun `a run keeps its files in a folder of its own, named for when it started`() {
        val output = output()

        assertThat(output.logs).isEqualTo(dir.resolve("state/tests/2026-03-09_140507"))
        assertThat(output.folder(testOutputDir = null)).isEqualTo(output.logs)
        assertThat(Files.isDirectory(output.logs)).isTrue()
    }

    @Test
    fun `the folder of a run is in the one the user or the workspace named`() {
        val named = dir.resolve("named")

        assertThat(output().folder(named)).isEqualTo(named.resolve("2026-03-09_140507"))
        // The log is kept where it would be without, since it starts before the workspace is read.
        assertThat(output().logs).isEqualTo(dir.resolve("state/tests/2026-03-09_140507"))
        // What --debug-output names holds the folders Maestro keeps in a home, and gives way to a test output folder.
        assertThat(output(debugOutput = "$dir/debug").logs).isEqualTo(dir.resolve("debug/.maestro/tests/2026-03-09_140507"))
        assertThat(output(debugOutput = "$dir/debug").folder(named)).isEqualTo(named.resolve("2026-03-09_140507"))
    }

    @Test
    fun `files that are wanted without a folder for each run go where the user said, or home`() {
        val named = dir.resolve("named")

        assertThat(output(debugOutput = "$dir/debug", flatten = true).folder(named)).isEqualTo(dir.resolve("debug"))
        assertThat(output(flatten = true).logs).isEqualTo(dir.resolve("home"))
    }

    @Test
    fun `each flow gets a folder by its name, which says the shard and is told apart from one of the same name`() {
        assertThat(TestOutput.flowFolder(dir, "Sign in")).isEqualTo(dir.resolve("Sign in"))
        assertThat(TestOutput.flowFolder(dir, "Sign in")).isEqualTo(dir.resolve("Sign in-2"))
        assertThat(TestOutput.flowFolder(dir, "Sign in")).isEqualTo(dir.resolve("Sign in-3"))
        assertThat(TestOutput.flowFolder(dir, "Sign in", shardIndex = 1)).isEqualTo(dir.resolve("Sign in-shard-2"))
        assertThat(TestOutput.flowFolder(dir, "a/b")).isEqualTo(dir.resolve("a_b"))
        assertThat(Files.isDirectory(dir.resolve("a_b"))).isTrue()
    }

    @Test
    fun `a name too long for a folder is cut where a character ends, and told apart by a hash`() {
        val long = "é".repeat(200)
        val other = "é".repeat(199) + "e"

        val name = TestOutput.flowFolderName(long, "-shard-12")

        assertThat(name.toByteArray(Charsets.UTF_8).size).isAtMost(255 - 3)
        assertThat(name).matches("é+-[0-9a-f]{8}-shard-12")
        assertThat(TestOutput.flowFolderName(other, "-shard-12")).isNotEqualTo(name)
        assertThat(TestOutput.flowFolderName("short", "")).isEqualTo("short")
    }

    @Test
    fun `the runs of more than two weeks ago are deleted, and the others kept`() {
        val runs = Files.createDirectories(dir.resolve("tests"))
        val old = Files.createDirectories(runs.resolve("old/flow"))
        Files.writeString(old.resolve("commands.json"), "[]")
        val recent = Files.createDirectories(runs.resolve("recent"))
        val current = Files.createDirectories(runs.resolve("current"))
        val now = Instant.now()
        for (path in listOf(old, old.parent)) Files.setLastModifiedTime(path, FileTime.from(now.minus(15, ChronoUnit.DAYS)))
        Files.setLastModifiedTime(recent, FileTime.from(now.minus(13, ChronoUnit.DAYS)))

        TestOutput.deleteOldRuns(current, now = now)

        assertThat(Files.exists(old.parent)).isFalse()
        assertThat(Files.exists(recent)).isTrue()
        assertThat(Files.exists(current)).isTrue()
    }
}
