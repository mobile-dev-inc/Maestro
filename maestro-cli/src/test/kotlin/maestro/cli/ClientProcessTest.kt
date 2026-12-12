package maestro.cli

import com.google.common.truth.Truth.assertThat
import maestro.cli.engine.FakeEngine
import maestro.cli.engine.WindowsArguments
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Properties
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

/**
 * Runs the client as `maestro` runs it, a JVM of its own, in front of an engine that reports how it was started.
 */
class ClientProcessTest {

    @TempDir
    lateinit var dir: Path

    private val engineDir get() = dir.resolve("lib dir").resolve("maestro-2")
    private val report get() = dir.resolve("report.properties")
    private val stdout get() = dir.resolve("stdout.txt")
    private val stderr get() = dir.resolve("stderr.txt")

    @BeforeEach
    fun installEngine() {
        Files.createDirectories(engineDir)
        Files.writeString(
            engineDir.resolve("engine.properties"),
            "main-class=${FakeEngine::class.java.name}\njvm-args=-Dengine.default=yes\n",
        )
        JarOutputStream(Files.newOutputStream(engineDir.resolve("fake-engine.jar"))).use { jar ->
            val classFile = FakeEngine::class.java.name.replace('.', '/') + ".class"
            jar.putNextEntry(JarEntry(classFile))
            FakeEngine::class.java.classLoader.getResourceAsStream(classFile)!!.use { it.copyTo(jar) }
            jar.closeEntry()
        }
    }

    @Test
    fun `the engine gets every argument as it was given`() {
        val arguments = listOf(
            "say", "hello world", "", """{"a": 1}""", "*.yaml", """C:\dir\""", "it's", "${'$'}HOME `x`", "a\tb", "--flag=x y",
        )

        val client = client(*arguments.toTypedArray())

        assertThat(client.exitCode).isEqualTo(0)
        assertThat(engineStarted().arguments).containsExactlyElementsIn(arguments).inOrder()
    }

    @Test
    fun `an invocation that only mentions a command of the client's goes to the engine`() {
        for (arguments in listOf(
            listOf("test", "mcp", "--include-tags", "smoke"),
            listOf("--device", "mcp", "test", "flow.yaml"),
            listOf("--help", "mcp"),
            listOf("--version", "mcp"),
            listOf("--port", "not a number", "mcp"),
            listOf("--no-such-option", "mcp"),
            listOf("--", "mcp"),
        )) {
            val client = client(*arguments.toTypedArray())

            assertThat(client.exitCode).isEqualTo(0)
            assertThat(engineStarted().arguments).containsExactlyElementsIn(arguments).inOrder()
            Files.delete(report)
        }
    }

    @Test
    fun `the engine writes to the client's stdout and stderr`() {
        client("say", "hi")

        assertThat(Files.readString(stdout).trim()).isEqualTo("out: hi")
        assertThat(Files.readString(stderr).trim()).isEqualTo("err: hi")
    }

    @Test
    fun `the engine reads the client's stdin`() {
        client("cat", stdin = "first line\nsecond line\n")

        assertThat(Files.readString(stdout)).isEqualTo("first line\nsecond line\n")
    }

    @Test
    fun `the client exits with the engine's exit code`() {
        assertThat(client("exit", "0").exitCode).isEqualTo(0)
        assertThat(client("exit", "7").exitCode).isEqualTo(7)
    }

    @Test
    fun `the engine runs in the directory the client was started in`() {
        client("say", "hi")

        assertThat(Paths.get(engineStarted().workingDirectory).toRealPath()).isEqualTo(dir.toRealPath())
    }

    @Test
    fun `the engine gets its own JVM options, then JAVA_OPTS, then MAESTRO_OPTS`() {
        client("say", "hi", environment = mapOf("JAVA_OPTS" to "-Dfrom.java=1 -Dspaced=\"a b\"", "MAESTRO_OPTS" to "-Dfrom.maestro=2"))

        assertThat(engineStarted().jvmOptions)
            .containsExactly("-Dengine.default=yes", "-Dfrom.java=1", "-Dspaced=a b", "-Dfrom.maestro=2").inOrder()
    }

    @Test
    fun `without an engine the client says the installation is incomplete`() {
        Files.delete(engineDir.resolve("engine.properties"))

        val client = client("test", "flow.yaml")

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(Files.readString(stderr)).contains("This Maestro installation is incomplete")
        assertThat(Files.readString(stderr)).contains(engineDir.toString())
        assertThat(Files.readString(stdout)).isEmpty()
    }

    @Test
    @DisabledOnOs(OS.WINDOWS, disabledReason = "Windows has no signal to send to one process")
    fun `a client told to stop tells the engine, and stays until the engine has shut down`() {
        val stopped = dir.resolve("engine-stopped.txt")
        val client = start("wait", stopped.toString())
        waitUntil { Files.exists(stdout) && Files.readString(stdout).contains("ready") }
        val engine = client.children().findFirst().get()

        client.destroy()

        assertThat(client.waitFor(30, TimeUnit.SECONDS)).isTrue()
        assertThat(client.exitValue()).isEqualTo(143)
        assertThat(engine.isAlive).isFalse()
        assertThat(Files.exists(stopped)).isTrue()
    }

    private class Exited(val exitCode: Int)

    private class EngineStarted(properties: Properties) {
        val arguments = (0 until properties.getProperty("args").toInt()).map { properties.getProperty("arg.$it") }
        val jvmOptions = properties.getProperty("jvm").lines().filter { it.isNotEmpty() }
        val workingDirectory: String = properties.getProperty("cwd")
    }

    private fun engineStarted() = EngineStarted(Properties().apply { Files.newInputStream(report).use(::load) })

    private fun client(vararg arguments: String, environment: Map<String, String> = emptyMap(), stdin: String? = null): Exited {
        val process = start(*arguments, environment = environment, stdin = stdin)
        check(process.waitFor(60, TimeUnit.SECONDS)) { "the client did not exit" }
        return Exited(process.exitValue())
    }

    private fun start(vararg arguments: String, environment: Map<String, String> = emptyMap(), stdin: String? = null): Process {
        val windows = System.getProperty("os.name").startsWith("Windows")
        val java = Paths.get(System.getProperty("java.home"), "bin", if (windows) "java.exe" else "java").toString()
        val rest = listOf(
            "-classpath", System.getProperty("java.class.path"),
            "-Dmaestro.engine2.dir=$engineDir",
            "maestro.cli.MainKt",
        ) + arguments
        val builder = ProcessBuilder(listOf(java) + if (windows) rest.map(WindowsArguments::quote) else rest)
            .directory(dir.toFile())
            .redirectOutput(stdout.toFile())
            .redirectError(stderr.toFile())
        if (stdin != null) {
            builder.redirectInput(Files.writeString(dir.resolve("stdin.txt"), stdin).toFile())
        }
        builder.environment().apply {
            keys.removeAll(setOf("JAVA_OPTS", "MAESTRO_OPTS"))
            put("FAKE_ENGINE_REPORT", report.toString())
            putAll(environment)
        }
        return builder.start()
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out waiting" }
            Thread.sleep(50)
        }
    }
}
