package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import maestro.TreeNode
import maestro.cli.CliError
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import picocli.CommandLine
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path
import kotlin.io.path.createDirectories

class PrintHierarchyCommandTest {

    @TempDir
    lateinit var tempDir: Path

    private val tree = TreeNode(
        attributes = mutableMapOf("text" to "Root"),
        children = listOf(
            TreeNode(
                attributes = mutableMapOf("text" to "Submit"),
                clickable = true,
            ),
        ),
    )

    @Test
    fun `--output writes only the JSON hierarchy to the target file and suppresses hierarchy output on stdout`() {
        val outputFile = tempDir.resolve("tree.json").toFile()
        val stdout = emit(tree, "--output", outputFile.absolutePath)

        val written = outputFile.readText()
        assertThat(written).contains("\"text\" : \"Root\"")
        assertThat(written).contains("\"text\" : \"Submit\"")
        assertThat(stdout).doesNotContain("\"text\"")
        assertThat(stdout).doesNotContain("Root")
        assertThat(stdout).doesNotContain("Submit")
    }

    @Test
    fun `--output with --compact writes only the CSV hierarchy to the target file`() {
        val outputFile = tempDir.resolve("tree.csv").toFile()
        val stdout = emit(tree, "--output", outputFile.absolutePath, "--compact")

        val written = outputFile.readText()
        assertThat(written).startsWith("element_num,depth,attributes,parent_num\n")
        assertThat(written).contains("text=Root")
        assertThat(written).contains("text=Submit")
        assertThat(written).contains("clickable=true")
        assertThat(stdout).doesNotContain("element_num,depth,attributes,parent_num")
        assertThat(stdout).doesNotContain("text=Root")
    }

    @Test
    fun `--output creates missing parent directories`() {
        val outputFile = tempDir.resolve("nested/dir/tree.json").toFile()
        emit(tree, "--output", outputFile.absolutePath)

        assertThat(outputFile.exists()).isTrue()
        assertThat(outputFile.readText()).contains("\"text\" : \"Root\"")
    }

    @Test
    fun `without --output the hierarchy is printed to stdout`() {
        val stdout = emit(tree)

        assertThat(stdout).contains("\"text\" : \"Root\"")
        assertThat(stdout).contains("\"text\" : \"Submit\"")
    }

    @Test
    fun `--output fails cleanly when the target path is an existing directory`() {
        val outputDir = tempDir.resolve("already-a-dir").createDirectories().toFile()

        val error = assertThrows<CliError> {
            emit(tree, "--output", outputDir.absolutePath)
        }

        assertThat(error.message).contains(outputDir.absolutePath)
        assertThat(error.message!!.lowercase()).contains("directory")
        assertThat(outputDir.isDirectory).isTrue()
        assertThat(outputDir.list()).isEmpty()
    }

    @Test
    fun `help documents --output`() {
        val help = CommandLine(PrintHierarchyCommand()).usageMessage
        assertThat(help).contains("--output")
    }

    private fun emit(tree: TreeNode, vararg args: String): String {
        val command = PrintHierarchyCommand()
        CommandLine(command).parseArgs(*args)
        return captureStdout { command.emitHierarchy(tree) }
    }

    private fun captureStdout(block: () -> Unit): String {
        val out = ByteArrayOutputStream()
        val previousOut = System.out
        System.setOut(PrintStream(out, true, Charsets.UTF_8))
        try {
            block()
            return out.toString(Charsets.UTF_8)
        } finally {
            System.setOut(previousOut)
        }
    }
}
