package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.cli.engine.Engine
import maestro.cli.engine.Engines
import org.junit.jupiter.api.Test
import picocli.CommandLine
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Holds the command line to what is recorded of it in `src/test/resources/commands`: for `maestro` and for
 * each of its commands, the help it prints and every option and parameter it takes.
 *
 * When a change to the command line is meant, record it by running this test with `MAESTRO_RECORD_COMMANDS=1`
 * set.
 */
class CommandDefinitionsTest {

    private val recorded = Paths.get("src/test/resources/commands")
    private val recording = System.getenv("MAESTRO_RECORD_COMMANDS") != null
    private val maestro2 = Engine(Engine.MAESTRO_2, classpath = "", mainClass = "", jvmArgs = emptyList())
    private val maestro3 = Engine(Engine.MAESTRO_3, classpath = "", mainClass = "", jvmArgs = emptyList())

    /** The whole command line, which is what is there with Maestro 3 installed. */
    private val maestro = maestroCommandLine(Engines(maestro2, maestro3))

    /** Each command that is recorded, by its file. `generate-completion` is picocli's, and is not. */
    private val commands: Map<Path, CommandLine> =
        mapOf(recorded.resolve("maestro.txt") to maestro) +
            maestro.subcommands.filterKeys { it != "generate-completion" }.map { (name, command) ->
                recorded.resolve("$name.txt") to command
            }

    @Test
    fun `maestro and each of its commands are as recorded`() {
        for ((file, command) in commands) {
            val description = describeCommand(command)
            if (recording) {
                Files.createDirectories(file.parent)
                Files.writeString(file, description)
            }

            assertWithMessage(
                "`${command.commandSpec.qualifiedName()}` is not as recorded in $file. If the change is meant, run this test " +
                    "with MAESTRO_RECORD_COMMANDS=1 to record it"
            ).that(description).isEqualTo(if (Files.exists(file)) Files.readString(file).replace("\r\n", "\n") else null)
        }
    }

    @Test
    fun `a command for Maestro 3 is listed only where Maestro 3 is installed`() {
        val without = maestroCommandLine(Engines(maestro2))

        assertThat(without.subcommands.getValue("hierarchy3").commandSpec.usageMessage().hidden()).isTrue()
        assertThat(without.getUsageMessage(CommandLine.Help.Ansi.OFF)).doesNotContain("hierarchy3")
        assertThat(maestro.subcommands.getValue("hierarchy3").commandSpec.usageMessage().hidden()).isFalse()
        assertThat(maestro.getUsageMessage(CommandLine.Help.Ansi.OFF)).contains("hierarchy3")
        // Nothing else about the command line depends on it.
        for (name in without.subcommands.keys - "hierarchy3" - "generate-completion") {
            assertThat(describeCommand(without.subcommands.getValue(name))).isEqualTo(describeCommand(maestro.subcommands.getValue(name)))
        }
    }

    @Test
    fun `nothing is recorded of a command that is not there`() {
        val files = Files.walk(recorded).use { paths -> paths.filter { Files.isRegularFile(it) }.toList() }

        assertThat(files).containsExactlyElementsIn(commands.keys)
    }

    /**
     * picocli sets the fields it is told about by reflection. A Kotlin `val` is a final field, and setting one
     * that way makes JDK 26 print a warning on every run.
     */
    @Test
    fun `picocli never binds into a final field`() {
        val bound = (listOf(maestro) + maestro.subcommands.values)
            .flatMap { command -> listOf(command.getCommand<Any>()) + command.commandSpec.mixins().values.map { it.userObject() } }
            .map { it.javaClass }
            .distinct()
            .flatMap { type -> type.declaredFields.map { field -> type to field } }
            .filter { (_, field) -> field.annotations.any { it.annotationClass.java.name.startsWith("picocli.") } }

        // Guards the test itself: with few fields found, the assertion below would say little.
        assertThat(bound.size).isGreaterThan(100)
        assertThat(bound.filter { (_, field) -> Modifier.isFinal(field.modifiers) }.map { (type, field) -> "${type.simpleName}.${field.name}" })
            .isEmpty()
    }
}
