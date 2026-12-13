package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.cli.appCommandLine
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Holds this engine's commands to the maestro client's definition of them.
 *
 * The client defines the command line and prints its help, from declarations of its own. It hands a command
 * to this engine as it was typed, and the engine reads the arguments with the declarations here. What the
 * client recorded of each command, in `maestro-cli/src/test/resources/commands`, is the help it prints and
 * every option and parameter it takes. This engine's declarations have to come to the same, or the help would
 * promise what the engine rejects.
 *
 * A change to a command is made in both places, and recorded by the client's `CommandDefinitionsTest`.
 */
class CommandDefinitionsTest {

    private val recorded: Path = Paths.get(System.getProperty("maestro.commandDefinitions"))
    private val app = appCommandLine()

    /** The commands the client hands to an engine: the ones recorded under `engine`. */
    private val engineCommands: List<String> =
        Files.list(recorded.resolve("engine")).use { files -> files.map { it.fileName.toString().removeSuffix(".txt") }.toList() }

    @Test
    fun `the commands are the ones the client hands to an engine`() {
        assertThat(engineCommands).isNotEmpty()
        assertThat(app.subcommands.keys).containsExactlyElementsIn(engineCommands)
    }

    @Test
    fun `each command is as the client defines it`() {
        for (name in engineCommands) {
            // Missing here, it has failed the test above.
            val command = app.subcommands[name] ?: continue

            assertWithMessage("`maestro $name` is not as the client defines it, in maestro-cli. A change to a command is made in both")
                .that(describeCommand(command))
                .isEqualTo(read(recorded.resolve("engine").resolve("$name.txt")))
        }
    }

    @Test
    fun `the options before a command are the ones the client defines`() {
        fun options(description: String) = description.lines().filter { it.startsWith("option ") }

        assertThat(options(describeCommand(app))).isNotEmpty()
        assertThat(options(describeCommand(app))).containsExactlyElementsIn(options(read(recorded.resolve("maestro.txt")))).inOrder()
    }

    private fun read(file: Path): String = Files.readString(file).replace("\r\n", "\n")
}
