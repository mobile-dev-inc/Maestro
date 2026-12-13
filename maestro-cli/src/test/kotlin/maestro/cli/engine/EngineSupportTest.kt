package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import maestro.cli.command.EngineCommand
import maestro.cli.command.maestroCommandLine
import org.junit.jupiter.api.Test
import picocli.CommandLine
import java.lang.reflect.Field

/** What only some engines have, and how the client turns it down for the others. See [EngineOnly]. */
class EngineSupportTest {

    private val maestro2 = Engine(Engine.MAESTRO_2, classpath = "", mainClass = "", jvmArgs = emptyList())

    /** An engine that has what every engine has, and nothing of its own. */
    private val another = Engine("another", classpath = "", mainClass = "", jvmArgs = emptyList())

    private fun unsupported(engine: Engine, vararg arguments: String): String? =
        EngineSupport.unsupported(maestroCommandLine(engine).parseArgs(*arguments), engine)

    /** The options of [command] that are marked, by their longest names. */
    private fun marked(command: CommandLine): List<String> =
        command.commandSpec.options()
            .filter { (it.userObject() as? Field)?.isAnnotationPresent(EngineOnly::class.java) == true }
            .map { it.longestName() }
            .sorted()

    @Test
    fun `a command that is handed to an engine whole is marked with the engines that run it`() {
        val whole = maestroCommandLine(maestro2).subcommands.values.filter { it.getCommand<Any>() is EngineCommand }

        assertThat(whole.map { it.commandName }).containsExactly("record", "query")
        for (command in whole) {
            assertThat(command.getCommand<Any>().javaClass.getAnnotation(EngineOnly::class.java)?.engines?.toList())
                .containsExactly(Engine.MAESTRO_2)
        }
    }

    /** A command the client runs that takes a method only some engines have. A new one belongs here, and gets the mark. */
    @Test
    fun `the commands that only some engines have are the ones listed here`() {
        val marked = maestroCommandLine(maestro2).subcommands.values
            .filter { it.getCommand<Any>().javaClass.isAnnotationPresent(EngineOnly::class.java) }

        assertThat(marked.map { it.commandName }).containsExactly("record", "query", "start-device")
    }

    /**
     * What the Maestro 2 engine has of its own, among the options of the commands every engine serves. A new
     * option that is passed on to the engine among its `options` belongs here, and gets the mark.
     */
    @Test
    fun `the options that only some engines have are the ones listed here`() {
        val maestro = maestroCommandLine(maestro2)
        val commands = mapOf("maestro" to maestro) + maestro.subcommands.filterValues { it.getCommand<Any>() !is EngineCommand }

        assertThat(commands.mapValues { marked(it.value) }.filterValues { it.isNotEmpty() }).containsExactly(
            "maestro", listOf("--driver-host-port", "--host", "--port"),
            "test", listOf("--analyze", "--apple-team-id", "--driver-host-port", "--headless", "--reinstall-driver", "--screen-size"),
            "hierarchy", listOf("--android-webview-hierarchy", "--apple-team-id", "--compact", "--reinstall-driver"),
            "check-syntax", listOf("--format"),
        )
    }

    @Test
    fun `the engine that has it all is turned down nothing`() {
        assertThat(unsupported(maestro2, "record", "flow.yaml")).isNull()
        assertThat(unsupported(maestro2, "--host", "10.0.0.2", "test", "--analyze", "--headless", "flows")).isNull()
        assertThat(unsupported(maestro2, "hierarchy", "--compact")).isNull()
    }

    @Test
    fun `an engine is turned down the commands and the options it has not`() {
        assertThat(unsupported(another, "record", "flow.yaml")).isEqualTo("`maestro record` is not available with the another engine.")
        assertThat(unsupported(another, "start-device", "--platform", "android"))
            .isEqualTo("`maestro start-device` is not available with the another engine.")
        assertThat(unsupported(another, "test", "--analyze", "flows")).isEqualTo("Option '--analyze' is not available with the another engine.")
        assertThat(unsupported(another, "hierarchy", "--compact")).isEqualTo("Option '--compact' is not available with the another engine.")
        assertThat(unsupported(another, "check-syntax", "--format", "json", "flow.yaml"))
            .isEqualTo("Option '--format' is not available with the another engine.")
        // An option before the command counts as much as one after it.
        assertThat(unsupported(another, "--port", "5038", "test", "flows")).isEqualTo("Option '--port' is not available with the another engine.")
    }

    @Test
    fun `what every engine has, and what is the client's own, is turned down no engine`() {
        assertThat(unsupported(another, "test", "flows", "--include-tags", "smoke", "-e", "A=b", "--shard-split", "2", "--format", "junit")).isNull()
        assertThat(unsupported(another, "--device", "emulator-5554", "--platform", "android", "hierarchy")).isNull()
        assertThat(unsupported(another, "check-syntax", "flow.yaml")).isNull()
        assertThat(unsupported(another, "mcp")).isNull()
        assertThat(unsupported(another, "login")).isNull()
        // An option the user did not give is not held against the engine, whatever it defaults to.
        assertThat(unsupported(another, "test", "flows")).isNull()
    }

    @Test
    fun `a command an engine has not is turned down whatever its arguments`() {
        val record = maestroCommandLine(another).subcommands.getValue("record")
        val test = maestroCommandLine(another).subcommands.getValue("test")

        assertThat(EngineSupport.unsupportedCommand(record, another)).isEqualTo("`maestro record` is not available with the another engine.")
        assertThat(EngineSupport.unsupportedCommand(record, maestro2)).isNull()
        assertThat(EngineSupport.unsupportedCommand(test, another)).isNull()
    }
}
