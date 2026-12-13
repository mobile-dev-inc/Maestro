package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Paths

class EngineProcessTest {

    private val engine = Engine(
        name = Engine.MAESTRO_2,
        classpath = "/opt/maestro/lib/maestro-engine-2/*",
        mainClass = "maestro.engine.api.EngineApiKt",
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
    fun `puts the engine's options first, then the user's, then what the engine is started with`() {
        val environment = mapOf("JAVA_OPTS" to "-Xmx4g", "MAESTRO_OPTS" to "-Dname='a b'")

        val command = process(windows = false, environment).command(listOf("--logs", "my runs/today", "*.yaml", ""))

        assertThat(command.drop(1)).containsExactly(
            "--enable-native-access=ALL-UNNAMED",
            "-Xmx4g",
            "-Dname=a b",
            "-classpath", "/opt/maestro/lib/maestro-engine-2/*",
            "maestro.engine.api.EngineApiKt",
            "--logs", "my runs/today", "*.yaml", "",
        ).inOrder()
    }

    @Test
    fun `starts the engine with nothing but where its log goes, when it is to keep or to print one`() {
        val process = process(windows = false, emptyMap())
        val logs = Paths.get("/runs/today")

        assertThat(process.apiCommand().last()).isEqualTo("maestro.engine.api.EngineApiKt")
        assertThat(process.apiCommand(logs = logs, verbose = true).takeLast(4))
            .containsExactly("maestro.engine.api.EngineApiKt", "--logs", logs.toAbsolutePath().toString(), "--verbose").inOrder()
    }

    @Test
    fun `on Windows quotes what java would otherwise read differently`() {
        val environment = mapOf("MAESTRO_OPTS" to """-Dname="a b"""")

        val command = process(windows = true, environment).command(listOf("--logs", "my runs/today", """{"a":1}""", ""))

        assertThat(command.drop(1)).containsExactly(
            "--enable-native-access=ALL-UNNAMED",
            "\"-Dname=a b\"",
            "-classpath", "\"/opt/maestro/lib/maestro-engine-2/*\"",
            "maestro.engine.api.EngineApiKt",
            "--logs", "\"my runs/today\"", """"{\"a\":1}"""", "\"\"",
        ).inOrder()
    }
}
