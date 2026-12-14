package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import maestro.cli.command.maestroCommandLine
import org.junit.jupiter.api.Test
import picocli.CommandLine
import java.lang.reflect.Field

/** What only some engines have, and how the client turns it down for the others. See [EngineOnly]. */
class EngineSupportTest {

    private val maestro2 = Engine(Engine.MAESTRO_2, classpath = "", mainClass = "", jvmArgs = emptyList())

    /** An engine that has what every engine has, and none of what is marked as Maestro 2's. */
    private val another = Engine(Engine.MAESTRO_3, classpath = "", mainClass = "", jvmArgs = emptyList())

    private fun maestro() = maestroCommandLine(Engines(maestro2, another))

    private fun unsupported(engine: Engine, vararg arguments: String): String? =
        EngineSupport.unsupported(maestro().parseArgs(*arguments), engine)

    /** The options of [command] that are marked, by their longest names. */
    private fun marked(command: CommandLine): List<String> =
        command.commandSpec.options()
            .filter { (it.userObject() as? Field)?.isAnnotationPresent(EngineOnly::class.java) == true }
            .map { it.longestName() }
            .sorted()

    /** A command that takes of an engine what only some engines have. A new one belongs here, and gets the mark. */
    @Test
    fun `the commands that only some engines have are the ones listed here`() {
        val marked = maestro().subcommands.values
            .filter { it.getCommand<Any>().javaClass.isAnnotationPresent(EngineOnly::class.java) }

        assertThat(marked.map { it.commandName }).containsExactly("query", "start-device")
        for (command in marked) {
            assertThat(command.getCommand<Any>().javaClass.getAnnotation(EngineOnly::class.java)?.engines?.toList())
                .containsExactly(Engine.MAESTRO_2)
        }
    }

    /**
     * What the Maestro 2 engine has of its own, among the options of the commands every engine serves. A new
     * option that is passed on to the engine among its `options` belongs here, and gets the mark.
     */
    @Test
    fun `the options that only some engines have are the ones listed here`() {
        val maestro = maestro()
        val commands = mapOf("maestro" to maestro) + maestro.subcommands

        assertThat(commands.mapValues { marked(it.value) }.filterValues { it.isNotEmpty() }).containsExactly(
            "maestro", listOf("--driver-host-port", "--host", "--port"),
            "test", listOf("--analyze", "--apple-team-id", "--driver-host-port", "--headless", "--reinstall-driver", "--screen-size"),
            "hierarchy", listOf("--android-webview-hierarchy", "--apple-team-id", "--compact", "--reinstall-driver"),
            "check-syntax", listOf("--format"),
            "record", listOf("--apple-team-id"),
        )
    }

    @Test
    fun `the engine that has it all is turned down nothing`() {
        assertThat(unsupported(maestro2, "query", "text=General")).isNull()
        assertThat(unsupported(maestro2, "start-device", "--platform", "android")).isNull()
        assertThat(unsupported(maestro2, "--host", "10.0.0.2", "test", "--analyze", "--headless", "flows")).isNull()
        assertThat(unsupported(maestro2, "hierarchy", "--compact")).isNull()
    }

    @Test
    fun `an engine is turned down the commands and the options it has not`() {
        assertThat(unsupported(another, "query", "text=General")).isEqualTo("`maestro query` is not available with Maestro 3.")
        assertThat(unsupported(another, "start-device", "--platform", "android"))
            .isEqualTo("`maestro start-device` is not available with Maestro 3.")
        assertThat(unsupported(another, "test", "--analyze", "flows")).isEqualTo("Option '--analyze' is not available with Maestro 3.")
        assertThat(unsupported(another, "hierarchy", "--compact")).isEqualTo("Option '--compact' is not available with Maestro 3.")
        assertThat(unsupported(another, "check-syntax", "--format", "json", "flow.yaml"))
            .isEqualTo("Option '--format' is not available with Maestro 3.")
        assertThat(unsupported(another, "record", "--apple-team-id", "ABCDE12345", "flow.yaml"))
            .isEqualTo("Option '--apple-team-id' is not available with Maestro 3.")
        // An option before the command counts as much as one after it.
        assertThat(unsupported(another, "--port", "5038", "test", "flows")).isEqualTo("Option '--port' is not available with Maestro 3.")
    }

    @Test
    fun `what every engine has, and what is the client's own, is turned down no engine`() {
        assertThat(unsupported(another, "test", "flows", "--include-tags", "smoke", "-e", "A=b", "--shard-split", "2", "--format", "junit")).isNull()
        assertThat(unsupported(another, "--device", "emulator-5554", "--platform", "android", "hierarchy")).isNull()
        assertThat(unsupported(another, "check-syntax", "flow.yaml")).isNull()
        assertThat(unsupported(another, "record", "flow.yaml")).isNull()
        assertThat(unsupported(another, "mcp")).isNull()
        assertThat(unsupported(another, "login")).isNull()
        // An option the user did not give is not held against the engine, whatever it defaults to.
        assertThat(unsupported(another, "test", "flows")).isNull()
    }

    @Test
    fun `an engine the client does not know by name is called by the name it has`() {
        val unknown = Engine("another", classpath = "", mainClass = "", jvmArgs = emptyList())

        assertThat(maestro2.title).isEqualTo("Maestro 2")
        assertThat(another.title).isEqualTo("Maestro 3")
        assertThat(unsupported(unknown, "hierarchy", "--compact")).isEqualTo("Option '--compact' is not available with the another engine.")
    }

    @Test
    fun `a command an engine has not is turned down whatever its arguments`() {
        val query = maestro().subcommands.getValue("query")
        val test = maestro().subcommands.getValue("test")

        assertThat(EngineSupport.unsupportedCommand(query, another)).isEqualTo("`maestro query` is not available with Maestro 3.")
        assertThat(EngineSupport.unsupportedCommand(query, maestro2)).isNull()
        assertThat(EngineSupport.unsupportedCommand(test, another)).isNull()
    }
}
