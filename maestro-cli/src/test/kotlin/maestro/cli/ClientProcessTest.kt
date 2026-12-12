package maestro.cli

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.cli.analytics.CommandArgsSanitizer
import maestro.cli.analytics.PostHogStandIn
import maestro.cli.engine.FakeEngine
import maestro.cli.engine.FakeEngineApi
import maestro.cli.engine.WindowsArguments
import org.junit.jupiter.api.Assumptions.assumeTrue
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
 *
 * The client reaches none of the services a real run talks to. It checks for no update, has a home and a
 * saved state of the test's own, and sends analytics only where a test stands in for PostHog.
 */
class ClientProcessTest {

    @TempDir
    lateinit var dir: Path

    private val engineDir get() = dir.resolve("lib dir").resolve("maestro-2")
    private val report get() = dir.resolve("report.properties")
    private val stdout get() = dir.resolve("stdout.txt")
    private val stderr get() = dir.resolve("stderr.txt")
    private val token get() = dir.resolve("home").resolve(".mobiledev").resolve("authtoken")
    private val version = ClientProcessTest::class.java.classLoader.getResourceAsStream("version.properties")!!
        .use { Properties().apply { load(it) } }
        .getProperty("version")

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
            listOf("list-devices"),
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

        assertThat(client("--device", "emulator-5554", "test", "-h", "flow.yaml").exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).startsWith("Usage: maestro test [-ch] [--analyze]")
        // No engine is started for what the client answers.
        assertThat(Files.exists(report)).isFalse()
    }

    @Test
    fun `the client answers the version itself`() {
        assertThat(client("--version").exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).isEqualTo(version + System.lineSeparator())

        // Asked for before a command, it is all that happens.
        assertThat(client("-v", "test", "flow.yaml").exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).isEqualTo(version + System.lineSeparator())
        assertThat(Files.exists(report)).isFalse()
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
            assertThat(Files.exists(report)).isFalse()
        }
    }

    @Test
    fun `the completion script covers every command, the client's too`() {
        assertThat(client("generate-completion").exitCode).isEqualTo(0)

        val script = Files.readString(stdout)
        assertThat(script).contains("maestro Bash Completion")
        assertThat(script).contains("--include-tags")
        assertThat(script).contains("--viewer-port")
        assertThat(Files.exists(report)).isFalse()
    }

    @Test
    fun `the client runs the commands that take no engine`() {
        for ((command, said) in mapOf(
            "chat" to "maestro chat has been discontinued.",
            "studio" to "Maestro Studio is no longer bundled with the CLI.",
            "bugreport" to "Please open an issue on GitHub: https://github.com/mobile-dev-inc/Maestro/issues/new?template=bug_report.yaml",
        )) {
            val client = client(command)

            assertWithMessage(Files.readString(stderr)).that(client.exitCode).isEqualTo(0)
            assertThat(Files.readString(stdout)).contains(said)
            assertThat(Files.exists(report)).isFalse()
        }
    }

    @Test
    fun `list-cloud-devices asks Maestro Cloud which devices it has`() {
        PostHogStandIn().use { cloud ->
            val client = client("list-cloud-devices", "--platform", "android", environment = mapOf("MAESTRO_API_URL" to cloud.url))

            assertWithMessage(Files.readString(stderr)).that(client.exitCode).isEqualTo(0)
            assertThat(Files.readString(stdout).lines().map { it.trim() }).containsAtLeast("Android", "Pixel 9   35, 34").inOrder()
            assertThat(Files.readString(stdout)).doesNotContain("iPhone 16")
            assertThat(Files.exists(report)).isFalse()
        }
    }

    @Test
    fun `what goes wrong in a command of the client's is said after an empty line, and fails the run`() {
        // Nothing listens there.
        val client = client("list-cloud-devices", environment = mapOf("MAESTRO_API_URL" to "http://127.0.0.1:9"))

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(Files.readString(stdout)).endsWith("Unable to reach Maestro Cloud. Please check your network connection and try again.${System.lineSeparator().repeat(2)}")
        assertThat(Files.readString(stderr)).startsWith("Request failed. Status code: null")
    }

    @Test
    fun `signing in without a browser to open says where to go, and keeps no token`() {
        val client = client("login", "--api-url", "http://127.0.0.1:9", jvm = listOf("-Djava.awt.headless=true"))

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(Files.readString(stdout)).contains("http://127.0.0.1:9/v2/maestroLogin/authUrl?port=")
        assertThat(Files.readString(stdout)).contains("Failed to open browser on this platform.")
        assertThat(Files.exists(token)).isFalse()
        assertThat(Files.exists(report)).isFalse()
    }

    @Test
    fun `signing out forgets the token, and is still the run of whoever was signed in`() {
        Files.createDirectories(token.parent)
        Files.writeString(token, "a-token")

        PostHogStandIn().use { postHog ->
            val client = client("logout", postHog = postHog, environment = mapOf("MAESTRO_API_URL" to postHog.url))

            assertWithMessage(Files.readString(stderr)).that(client.exitCode).isEqualTo(0)
            assertThat(Files.readString(stdout)).contains("Logged out.")
            assertThat(Files.exists(token)).isFalse()
            assertThat(Files.exists(report)).isFalse()
            val loggedOut = postHog.event("user_logged_out").properties
            assertThat(loggedOut).containsAtLeast("email", "ada@example.com", "org_id", "org-1")
            assertThat(loggedOut).doesNotContainKey("\$process_person_profile")
        }
    }

    @Test
    fun `the client reports a run it answers itself`() {
        PostHogStandIn().use { postHog ->
            val arguments = arrayOf("--device", "emulator-5554", "test", "--help")

            assertThat(client(*arguments, postHog = postHog).exitCode).isEqualTo(0)

            val run = postHog.events().single()
            assertThat(run.name).isEqualTo("maestro_cli_command_run")
            assertThat(run.properties).containsAtLeast(
                "command", "test",
                "commandStringUsed", CommandArgsSanitizer.sanitize(arguments),
                "app", "cli",
                "cli_version", version,
                // Nobody is signed in.
                "\$process_person_profile", false,
            )
            assertThat(Files.exists(report)).isFalse()
        }
    }

    @Test
    fun `the client reports a command line that does not parse, under the command it got as far as`() {
        PostHogStandIn().use { postHog ->
            client("no-such-command", postHog = postHog)
            client("record", "--no-such-option", "flow.yaml", engine = "exit 2", postHog = postHog)

            assertThat(postHog.events().map { it.name to it.properties["command"] })
                .containsExactly("maestro_cli_command_run" to "maestro", "maestro_cli_command_run" to "record")
        }
    }

    @Test
    fun `the client reports how a run of the engine's started and ended`() {
        PostHogStandIn().use { postHog ->
            assertThat(client("-p", "android", "test", "flow.yaml", engine = "exit 1", postHog = postHog).exitCode).isEqualTo(1)

            assertThat(postHog.events().map { it.name })
                .containsExactly("maestro_cli_command_run", "test_run_started", "test_run_finished")
            val finished = postHog.event("test_run_finished").properties
            assertThat(finished).containsAtLeast("status", "ERROR", "commandStringUsed", CommandArgsSanitizer.sanitize(arrayOf("-p", "android", "test", "flow.yaml")))
            assertThat((finished.getValue("durationMs") as Number).toLong()).isAtLeast(0)
            // One sender for the lot: the machine's id, which the saved state holds.
            assertThat(postHog.events().map { it.distinctId }.toSet()).hasSize(1)
            assertThat(Files.readString(dir.resolve("state/maestro/analytics.json"))).contains(postHog.events().first().distinctId)
        }
    }

    @Test
    fun `the runs of someone signed in are reported as theirs`() {
        PostHogStandIn().use { postHog ->
            client(
                "hierarchy",
                postHog = postHog,
                environment = mapOf("MAESTRO_CLOUD_API_KEY" to "a-token", "MAESTRO_API_URL" to postHog.url),
            )

            val finished = postHog.event("print_hierarchy_finished").properties
            assertThat(finished).containsAtLeast("success", true, "email", "ada@example.com", "org_id", "org-1")
            assertThat(finished).containsEntry("\$groups", mapOf("company" to "org-1"))
            assertThat(finished).doesNotContainKey("\$process_person_profile")
            // Identified once, for all the events of the run.
            assertThat(postHog.events().count { it.name == "\$identify" }).isEqualTo(1)
        }
    }

    @Test
    fun `a first run is told about analytics, once and before anything else`() {
        PostHogStandIn().use { postHog ->
            client("--version", postHog = postHog)
            assertThat(Files.readString(stdout).lines()).containsExactly(
                "Anonymous analytics enabled. To opt out, set MAESTRO_CLI_NO_ANALYTICS environment variable to any value before running Maestro.",
                "",
                version,
                "",
            ).inOrder()

            client("--version", postHog = postHog)
            assertThat(Files.readString(stdout)).isEqualTo(version + System.lineSeparator())
        }
    }

    @Test
    fun `an MCP server's stdout is the protocol's on a first run too`() {
        PostHogStandIn().use { postHog ->
            assertThat(client("mcp", "--no-viewer", postHog = postHog, stdin = "").exitCode).isEqualTo(0)

            assertThat(Files.readString(stdout)).isEmpty()
            assertThat(Files.readString(stderr)).startsWith("Anonymous analytics enabled.")
            assertThat(postHog.events().map { it.name to it.properties["command"] }).containsExactly("maestro_cli_command_run" to "mcp")
        }
    }

    @Test
    fun `whoever opted out of analytics is told nothing, and nothing is sent`() {
        PostHogStandIn().use { postHog ->
            client("test", "flow.yaml", postHog = postHog, environment = mapOf("MAESTRO_CLI_NO_ANALYTICS" to "1"))

            assertThat(Files.readString(stdout)).isEmpty()
            assertThat(postHog.events()).isEmpty()
        }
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

    @Test
    @DisabledOnOs(OS.WINDOWS, disabledReason = "Windows has no signal to die of")
    fun `an interrupted client dies of the interrupt, once the engine has shut down`() {
        // A JVM cannot tell a process that a signal killed from one that exited with 128 plus the signal's
        // number. A shell can, and so can perl, which here starts the client and prints the signal it died of.
        // It starts the client heeding interrupts, as a terminal would: a build's JVM may well ignore them,
        // and what it starts would then too.
        val perl = listOf(
            "perl", "-e",
            "my \$pid = fork; unless (\$pid) { \$SIG{INT} = 'DEFAULT'; exec @ARGV } waitpid \$pid, 0; print \$? & 127",
        )
        assumeTrue(runCatching { ProcessBuilder("perl", "-e", "1").start().waitFor() == 0 }.getOrDefault(false), "perl is not installed")
        val stopped = dir.resolve("engine-stopped.txt")
        val underPerl = start("test", "flow.yaml", engine = "wait $stopped", under = perl)
        waitUntil { Files.exists(stdout) && Files.readString(stdout).contains("ready") }
        val client = underPerl.children().findFirst().get()
        val engine = client.children().findFirst().get()

        assertThat(ProcessBuilder("kill", "-INT", client.pid().toString()).start().waitFor()).isEqualTo(0)

        assertThat(underPerl.waitFor(30, TimeUnit.SECONDS)).isTrue()
        assertThat(Files.readString(stdout).lines().last()).isEqualTo("2")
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
        postHog: PostHogStandIn? = null,
        jvm: List<String> = emptyList(),
    ): Exited {
        val process = start(*arguments, engine = engine, environment = environment, stdin = stdin, postHog = postHog, jvm = jvm)
        check(process.waitFor(60, TimeUnit.SECONDS)) { "the client did not exit" }
        return Exited(process.exitValue())
    }

    private fun start(
        vararg arguments: String,
        engine: String = "",
        environment: Map<String, String> = emptyMap(),
        stdin: String? = null,
        /** Where analytics go. Without it they are off, as for someone who opted out. */
        postHog: PostHogStandIn? = null,
        /** A command to start the client with, which gets the client's command line as its arguments. */
        under: List<String> = emptyList(),
        /** Options for the client's JVM, on top of the ones every test's client gets. */
        jvm: List<String> = emptyList(),
    ): Process {
        val windows = System.getProperty("os.name").startsWith("Windows")
        val java = Paths.get(System.getProperty("java.home"), "bin", if (windows) "java.exe" else "java").toString()
        val rest = listOf(
            "-classpath", System.getProperty("java.class.path"),
            "-Dmaestro.engine2.dir=$engineDir",
            "-Duser.home=${dir.resolve("home")}",
            // Should the client ever lose track of where it was told to send analytics, they still go nowhere.
            "-Dhttps.proxyHost=127.0.0.1", "-Dhttps.proxyPort=9",
        ) + jvm + listOfNotNull(postHog?.let { "-Dmaestro.analytics.host=${it.url}" }) + listOf(
            "maestro.cli.MainKt",
        ) + arguments
        val builder = ProcessBuilder(under + listOf(java) + if (windows) rest.map(WindowsArguments::quote) else rest)
            .directory(dir.toFile())
            .redirectOutput(stdout.toFile())
            .redirectError(stderr.toFile())
        if (stdin != null) {
            builder.redirectInput(Files.writeString(dir.resolve("stdin.txt"), stdin).toFile())
        }
        builder.environment().apply {
            keys.removeAll(setOf("JAVA_OPTS", "MAESTRO_OPTS", "MAESTRO_CLOUD_API_KEY", "MAESTRO_API_URL", "MAESTRO_CLI_NO_ANALYTICS"))
            put("FAKE_ENGINE_REPORT", report.toString())
            put("FAKE_ENGINE_ACTION", engine)
            put("MAESTRO_DISABLE_UPDATE_CHECK", "true")
            put("XDG_STATE_HOME", dir.resolve("state").toString())
            if (postHog == null) put("MAESTRO_CLI_NO_ANALYTICS", "1")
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
