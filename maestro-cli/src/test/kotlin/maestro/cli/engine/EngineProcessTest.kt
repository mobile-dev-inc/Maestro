package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Paths

class EngineProcessTest {

    private val engine = Engine(
        classpath = "/opt/maestro/lib/maestro-2/*",
        mainClass = "maestro.cli.AppKt",
        jvmArgs = listOf("--enable-native-access=ALL-UNNAMED"),
    )

    private fun process(windows: Boolean, environment: Map<String, String> = emptyMap()) =
        EngineProcess(engine, environment, windows, javaHome = Paths.get("/jdk"))

    @Test
    fun `starts the engine on the client's own JVM`() {
        assertThat(process(windows = false).command(emptyList()).first()).isEqualTo(Paths.get("/jdk/bin/java").toString())
        assertThat(process(windows = true).command(emptyList()).first()).isEqualTo(Paths.get("/jdk/bin/java.exe").toString())
    }

    @Test
    fun `puts the engine's options first, then the user's, then the arguments as they came`() {
        val environment = mapOf("JAVA_OPTS" to "-Xmx4g", "MAESTRO_OPTS" to "-Dname='a b'")

        val command = process(windows = false, environment).command(listOf("test", "my flow.yaml", "*.yaml", ""))

        assertThat(command.drop(1)).containsExactly(
            "--enable-native-access=ALL-UNNAMED",
            "-Xmx4g",
            "-Dname=a b",
            "-classpath", "/opt/maestro/lib/maestro-2/*",
            "maestro.cli.AppKt",
            "test", "my flow.yaml", "*.yaml", "",
        ).inOrder()
    }

    @Test
    fun `puts what the client tells the engine after the user's options, so that it has the last word`() {
        val environment = mapOf("MAESTRO_OPTS" to "-Dmaestro.analysisFiles=/elsewhere")

        val command = process(windows = false, environment)
            .command(listOf("test", "flow.yaml"), properties = mapOf("maestro.analysisFiles" to "/tmp/a run.json"))

        assertThat(command.drop(1)).containsExactly(
            "--enable-native-access=ALL-UNNAMED",
            "-Dmaestro.analysisFiles=/elsewhere",
            "-Dmaestro.analysisFiles=/tmp/a run.json",
            "-classpath", "/opt/maestro/lib/maestro-2/*",
            "maestro.cli.AppKt",
            "test", "flow.yaml",
        ).inOrder()
    }

    @Test
    fun `starts the engine's API with nothing after its class, unless there is a log to keep or to print`() {
        val api = Engine("/opt/maestro/lib/maestro-2/*", "maestro.cli.AppKt", jvmArgs = emptyList(), apiMainClass = "maestro.cli.engineapi.EngineApiKt")
        val process = EngineProcess(api, emptyMap(), windows = false, javaHome = Paths.get("/jdk"))
        val logs = Paths.get("/runs/today")

        assertThat(process.apiCommand().takeLast(1)).containsExactly("maestro.cli.engineapi.EngineApiKt")
        assertThat(process.apiCommand(logs = logs, verbose = true).takeLast(4))
            .containsExactly("maestro.cli.engineapi.EngineApiKt", "--logs", logs.toAbsolutePath().toString(), "--verbose").inOrder()
    }

    @Test
    fun `on Windows quotes what java would otherwise read differently`() {
        val environment = mapOf("MAESTRO_OPTS" to """-Dname="a b"""")

        val command = process(windows = true, environment).command(listOf("test", "my flow.yaml", """{"a":1}""", ""))

        assertThat(command.drop(1)).containsExactly(
            "--enable-native-access=ALL-UNNAMED",
            "\"-Dname=a b\"",
            "-classpath", "\"/opt/maestro/lib/maestro-2/*\"",
            "maestro.cli.AppKt",
            "test", "\"my flow.yaml\"", """"{\"a\":1}"""", "\"\"",
        ).inOrder()
    }
}
