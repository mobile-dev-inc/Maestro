package maestro.cli

import maestro.cli.analytics.PostHogStandIn
import maestro.cli.engine.FakeEngine
import maestro.cli.engine.FakeEngineApi
import maestro.cli.engine.WindowsArguments
import org.junit.jupiter.api.BeforeEach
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
 *
 * A test class extends it, and has a client and a fake engine of its own for each test.
 */
abstract class ClientProcess {

    @TempDir
    lateinit var dir: Path

    protected val engineDir get() = dir.resolve("lib dir").resolve("maestro-2")
    protected val report get() = dir.resolve("report.properties")
    protected val stdout get() = dir.resolve("stdout.txt")
    protected val stderr get() = dir.resolve("stderr.txt")
    protected val requests get() = dir.resolve("requests.txt")
    protected val token get() = dir.resolve("home").resolve(".mobiledev").resolve("authtoken")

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

    protected class Exited(val exitCode: Int)

    protected class EngineStarted(properties: Properties) {
        val arguments = (0 until properties.getProperty("args").toInt()).map { properties.getProperty("arg.$it") }
        val jvmOptions = properties.getProperty("jvm").orEmpty().lines().filter { it.isNotEmpty() }
        val workingDirectory: String = properties.getProperty("cwd")
    }

    protected fun engineStarted() = EngineStarted(Properties().apply { Files.newInputStream(report).use(::load) })

    /** The methods the engine's API was asked for, in order. */
    protected fun engineAsked(): List<String> =
        Files.readAllLines(requests).map { Regex("\"method\":\"([a-z_]+)\"").find(it)!!.groupValues[1] }

    protected fun client(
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

    protected fun start(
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
            // The client is a person's, wherever the tests run: a CI system's is told less, and counted differently.
            keys.removeAll(CI_VARIABLES)
            put("MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED", "true")
            put("FAKE_ENGINE_REPORT", report.toString())
            put("FAKE_ENGINE_ACTION", engine)
            put("MAESTRO_DISABLE_UPDATE_CHECK", "true")
            put("XDG_STATE_HOME", dir.resolve("state").toString())
            if (postHog == null) put("MAESTRO_CLI_NO_ANALYTICS", "1")
            putAll(environment)
        }
        return builder.start()
    }

    /** [text] as JSON writes it. */
    protected fun jsonText(text: String): String = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    /** What the client wrote to stderr itself: the fake engine's API greets on stdout, which the client passes on there. */
    protected fun clientErrors(): String =
        Files.readString(stderr).removePrefix("Fake engine, ready when you are" + System.lineSeparator())

    protected fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out waiting" }
            Thread.sleep(50)
        }
    }

    protected companion object {
        /** What tells Maestro that a CI system is running it. See CiUtils. */
        val CI_VARIABLES = setOf(
            "MDEV_CI", "APPVEYOR", "BITBUCKET_BUILD_NUMBER", "BITRISE_IO", "BUILDKITE", "CIRCLECI", "CIRRUS_CI", "DRONE",
            "GITHUB_ACTIONS", "GITLAB_CI", "JENKINS_HOME", "TEAMCITY_VERSION", "TF_BUILD", "CI",
        )
    }
}
