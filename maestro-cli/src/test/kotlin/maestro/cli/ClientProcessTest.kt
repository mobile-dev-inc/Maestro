package maestro.cli

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.cli.engine.FakeEngine
import maestro.cli.engine.FakeEngineApi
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
 * Runs the client as `maestro` runs it, a JVM of its own, in front of an engine that reports how it was started
 * and then does what the test's `engine` argument says.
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
            "main-class=${FakeEngine::class.java.name}\napi-main-class=${FakeEngineApi::class.java.name}\njvm-args=-Dengine.default=yes\n",
        )
        JarOutputStream(Files.newOutputStream(engineDir.resolve("fake-engine.jar"))).use { jar ->
            for (type in listOf(FakeEngine::class.java, FakeEngineApi::class.java)) {
                val classFile = type.name.replace('.', '/') + ".class"
                jar.putNextEntry(JarEntry(classFile))
                type.classLoader.getResourceAsStream(classFile)!!.use { it.copyTo(jar) }
                jar.closeEntry()
            }
        }
    }

    @Test
    fun `the engine gets its command with every argument as it was given`() {
        val arguments = listOf(
            "test", "hello world", "", """{"a": 1}""", "*.yaml", """C:\dir\""", "it's", "${'$'}HOME `x`", "a\tb", "--env=x=y z",
        )

        val client = client(*arguments.toTypedArray())

        assertThat(client.exitCode).isEqualTo(0)
        assertThat(engineStarted().arguments).containsExactlyElementsIn(arguments).inOrder()
    }

    @Test
    fun `a command of the engine's goes to the engine wherever it comes, and whatever else is said`() {
        for (arguments in listOf(
            listOf("--verbose", "--device", "emulator-5554", "-p", "android", "test", "flow.yaml"),
            listOf("test", "mcp", "--include-tags", "smoke"),
            listOf("test", "--device", "mcp", "flow.yaml"),
            listOf("hierarchy", "--compact"),
            listOf("login"),
        )) {
            val client = client(*arguments.toTypedArray(), engine = "exit 5")

            assertWithMessage(Files.readString(stderr)).that(client.exitCode).isEqualTo(5)
            assertThat(engineStarted().arguments).containsExactlyElementsIn(arguments).inOrder()
            Files.delete(report)
        }
    }

    @Test
    fun `what is wrong with the arguments of an engine's command is the engine's to say`() {
        for (arguments in listOf(
            listOf("test"),
            listOf("test", "--no-such-option", "flow.yaml"),
            listOf("test", "--shard-all", "not a number", "flow.yaml"),
            listOf("--device", "emulator-5554", "cloud", "--format", "no-such-format", "app.apk", "flows"),
            listOf("start-device"),
        )) {
            val client = client(*arguments.toTypedArray(), engine = "exit 2")

            assertThat(client.exitCode).isEqualTo(2)
            assertThat(engineStarted().arguments).containsExactlyElementsIn(arguments).inOrder()
            assertThat(Files.readString(stderr)).isEmpty()
            Files.delete(report)
        }
    }

    @Test
    fun `the client answers help itself, for maestro and for a command`() {
        assertThat(client("--help").exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).startsWith("Usage: maestro [-hv] [--[no-]ansi] [--verbose] [-p=<platform>] [--udid=<deviceId>] [COMMAND]")
        assertThat(Files.readString(stdout)).contains("\n  mcp ")
        assertThat(Files.readString(stderr)).isEmpty()
        // What the client answers alone, it has the engine report: under the command's name, as it was typed.
        assertThat(engineStarted().arguments).containsExactly("maestro", "--help").inOrder()

        assertThat(client("--device", "emulator-5554", "test", "-h", "flow.yaml").exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).startsWith("Usage: maestro test [-ch] [--analyze]")
        assertThat(engineStarted().arguments).containsExactly("test", "--device", "emulator-5554", "test", "-h", "flow.yaml").inOrder()
    }

    @Test
    fun `the client answers the version itself`() {
        val version = ClientProcessTest::class.java.classLoader.getResourceAsStream("version.properties")!!
            .use { Properties().apply { load(it) } }
            .getProperty("version")

        assertThat(client("--version").exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).isEqualTo(version + System.lineSeparator())
        assertThat(engineStarted().arguments).containsExactly("maestro", "--version").inOrder()

        // Asked for before a command, it is all that happens.
        assertThat(client("-v", "test", "flow.yaml").exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).isEqualTo(version + System.lineSeparator())
        assertThat(engineStarted().arguments).containsExactly("test", "-v", "test", "flow.yaml").inOrder()
    }

    @Test
    fun `a command line that names no command is a usage error of the client's`() {
        for ((arguments, error) in listOf(
            listOf<String>() to "Missing required subcommand${System.lineSeparator()}Usage: maestro [-hv]",
            listOf("no-such-command") to "Unmatched argument at index 0: 'no-such-command'",
            listOf("--no-such-option", "test", "flow.yaml") to "Unknown option: '--no-such-option'",
            listOf("--port", "not a number", "mcp") to "Invalid value for option '--port': 'not a number' is not an int",
            // A command's name is not taken for the value of an option, as it never was.
            listOf("--device", "mcp", "test", "flow.yaml") to "Expected parameter for option '--device' but found 'mcp'",
            listOf("--", "mcp") to "Unmatched argument at index 1: 'mcp'",
        )) {
            val client = client(*arguments.toTypedArray())

            assertThat(client.exitCode).isEqualTo(2)
            assertThat(Files.readString(stderr)).startsWith(error)
            assertThat(Files.readString(stdout)).isEmpty()
            assertThat(engineStarted().arguments).containsExactlyElementsIn(listOf("maestro") + arguments).inOrder()
            Files.delete(report)
        }
    }

    @Test
    fun `the completion script covers every command, the client's too`() {
        assertThat(client("generate-completion").exitCode).isEqualTo(0)

        val script = Files.readString(stdout)
        assertThat(script).contains("maestro Bash Completion")
        assertThat(script).contains("--include-tags")
        assertThat(script).contains("--viewer-port")
        assertThat(engineStarted().arguments).containsExactly("generate-completion", "generate-completion").inOrder()
    }

    @Test
    fun `the engine writes to the client's stdout and stderr`() {
        client("test", "flow.yaml", engine = "say hi")

        assertThat(Files.readString(stdout).trim()).isEqualTo("out: hi")
        assertThat(Files.readString(stderr).trim()).isEqualTo("err: hi")
    }

    @Test
    fun `the engine reads the client's stdin`() {
        client("check-syntax", "-", engine = "cat", stdin = "first line\nsecond line\n")

        assertThat(Files.readString(stdout)).isEqualTo("first line\nsecond line\n")
    }

    @Test
    fun `the client exits with the engine's exit code`() {
        assertThat(client("test", "flow.yaml", engine = "exit 0").exitCode).isEqualTo(0)
        assertThat(client("test", "flow.yaml", engine = "exit 7").exitCode).isEqualTo(7)
    }

    @Test
    fun `the engine runs in the directory the client was started in`() {
        client("test", "flow.yaml")

        assertThat(Paths.get(engineStarted().workingDirectory).toRealPath()).isEqualTo(dir.toRealPath())
    }

    @Test
    fun `the engine gets its own JVM options, then JAVA_OPTS, then MAESTRO_OPTS`() {
        client("test", "flow.yaml", environment = mapOf("JAVA_OPTS" to "-Dfrom.java=1 -Dspaced=\"a b\"", "MAESTRO_OPTS" to "-Dfrom.maestro=2"))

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
        val client = start("test", "flow.yaml", engine = "wait $stopped")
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
        val jvmOptions = properties.getProperty("jvm").orEmpty().lines().filter { it.isNotEmpty() }
        val workingDirectory: String = properties.getProperty("cwd")
    }

    private fun engineStarted() = EngineStarted(Properties().apply { Files.newInputStream(report).use(::load) })

    private fun client(
        vararg arguments: String,
        engine: String = "",
        environment: Map<String, String> = emptyMap(),
        stdin: String? = null,
    ): Exited {
        val process = start(*arguments, engine = engine, environment = environment, stdin = stdin)
        check(process.waitFor(60, TimeUnit.SECONDS)) { "the client did not exit" }
        return Exited(process.exitValue())
    }

    private fun start(
        vararg arguments: String,
        engine: String = "",
        environment: Map<String, String> = emptyMap(),
        stdin: String? = null,
    ): Process {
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
            put("FAKE_ENGINE_ACTION", engine)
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
