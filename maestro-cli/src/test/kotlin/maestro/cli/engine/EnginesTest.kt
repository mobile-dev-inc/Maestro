package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import maestro.cli.CliError
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/** Which engine runs which flows, and what is said when the one that is needed is not installed. */
class EnginesTest {

    @TempDir
    lateinit var dir: Path

    private val maestro2 = Engine(Engine.MAESTRO_2, classpath = "", mainClass = "", jvmArgs = emptyList())
    private val maestro3 = Engine(Engine.MAESTRO_3, classpath = "", mainClass = "", jvmArgs = emptyList())

    private fun workspace(name: String, config: String? = null): File {
        // A repository of its own, so that nothing above the temp folder is read.
        val folder = Files.createDirectories(dir.resolve(name))
        Files.createDirectories(folder.resolve(".git"))
        if (config != null) Files.writeString(folder.resolve("config.yaml"), config)
        return folder.toFile()
    }

    @Test
    fun `flows are run by the engine for the version they are written for`() {
        val engines = Engines(maestro2, maestro3)

        assertThat(engines.forFlows(listOf(workspace("three", "version: 3")))).isSameInstanceAs(maestro3)
        assertThat(engines.forFlows(listOf(workspace("two", "version: 2")))).isSameInstanceAs(maestro2)
        assertThat(engines.forFlows(listOf(workspace("plain")))).isSameInstanceAs(maestro2)
        assertThat(engines.forFlows(emptyList())).isSameInstanceAs(maestro2)
    }

    @Test
    fun `flows for Maestro 3 say what is missing where it is not installed`() {
        val workspace = workspace("three", "version: 3")
        val engines = Engines.installed(maestro2, dir.resolve("engines").resolve("maestro-engine-3"))

        val error = assertThrows<CliError> { engines.forFlows(listOf(workspace)) }

        assertThat(error.message).isEqualTo(
            "These flows are written for Maestro 3 (`version: 3` in ${workspace.resolve("config.yaml")}), and Maestro 3 is not installed.\n" +
                "Maestro looks for it in ${dir.resolve("engines").resolve("maestro-engine-3")}"
        )
        // Flows for Maestro 2 need nothing of it.
        assertThat(engines.forFlows(listOf(workspace("two")))).isSameInstanceAs(maestro2)
        assertThat(engines.maestro3).isNull()
    }

    @Test
    fun `Maestro 3 is the engine installed in its folder`() {
        val installed = Files.createDirectories(dir.resolve("engines").resolve("maestro-engine-3"))
        Files.writeString(installed.resolve("engine.properties"), "main-class=example.Main\njvm-args=-Xmx1g\n")

        val found = Engines.installed(maestro2, installed).maestro3

        assertThat(found?.name).isEqualTo(Engine.MAESTRO_3)
        assertThat(found?.title).isEqualTo("Maestro 3")
        assertThat(found?.mainClass).isEqualTo("example.Main")
        assertThat(found?.jvmArgs).containsExactly("-Xmx1g")
        assertThat(found?.classpath).isEqualTo("$installed${File.separator}*")
    }

    @Test
    fun `a folder with no engine in it is no Maestro 3`() {
        val empty = Files.createDirectories(dir.resolve("engines").resolve("maestro-engine-3"))

        assertThat(Engines.installed(maestro2, empty).maestro3).isNull()
        assertThat(Engines.installed(maestro2, dir.resolve("nowhere")).maestro3).isNull()
    }
}
