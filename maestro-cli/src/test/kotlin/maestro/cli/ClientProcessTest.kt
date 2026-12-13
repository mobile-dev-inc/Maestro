package maestro.cli

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.cli.analytics.CommandArgsSanitizer
import maestro.cli.analytics.PostHogStandIn
import maestro.cli.cloud.writeIosApp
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
import java.util.Base64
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
    private val requests get() = dir.resolve("requests.txt")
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
            listOf("start-device", "--platform", "android"),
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
    fun `check-syntax has the engine check the files, prints its report as it is, and exits by how the check went`() {
        for ((file, exitCode) in mapOf("login.yaml" to 0, "broken.yaml" to 1, "missing.yaml" to 2)) {
            val client = client(
                "check-syntax", "--format", "json", file, "flows/other.yaml",
                environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString()),
            )

            assertWithMessage(Files.readString(stderr)).that(client.exitCode).isEqualTo(exitCode)
            assertThat(Files.readString(stdout)).startsWith("The fake engine's report\n  on two lines, ")
            assertThat(Files.readString(stdout)).endsWith("\n")
            assertThat(clientErrors()).isEmpty()
            // The files go as they were named, with where they were named from, and the options as the engine's own.
            val asked = Files.readAllLines(requests).single()
            assertThat(asked).contains(""""method":"check_syntax"""")
            assertThat(asked).contains(""""files":["$file","flows/other.yaml"]""")
            assertThat(asked).contains(""""cwd":${jsonText(dir.toRealPath().toString())}""")
            assertThat(asked).contains(""""options":{"format":"JSON"}""")
            assertThat(asked).doesNotContain("stdin")
            // No command of the engine's was run: it was asked, over its API.
            assertThat(engineStarted().arguments).isEmpty()
            Files.delete(requests)
            Files.delete(report)
        }
    }

    @Test
    fun `check-syntax reads a flow from stdin itself, and hands it to the engine`() {
        val client = client(
            "check-syntax", "-",
            stdin = "- tapOn: broken\n",
            environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString()),
        )

        assertWithMessage(Files.readString(stderr)).that(client.exitCode).isEqualTo(1)
        val asked = Files.readAllLines(requests).single()
        assertThat(asked).contains(""""files":["-"]""")
        assertThat(asked).contains(""""stdin":"- tapOn: broken\n"""")
        assertThat(asked).contains(""""options":{"format":"TEXT"}""")

        // Stdin and files do not go together, which takes no engine to say.
        Files.delete(report)
        val mixed = client("check-syntax", "-", "login.yaml", stdin = "- back\n")
        assertThat(mixed.exitCode).isEqualTo(2)
        assertThat(Files.readString(stderr)).isEqualTo("\"-\" (stdin) can't be combined with files" + System.lineSeparator())
        assertThat(Files.readString(stdout)).isEmpty()
        assertThat(Files.exists(report)).isFalse()
    }

    @Test
    fun `what is wrong with the arguments of check-syntax is the client's to say, and a check the engine cannot make fails the run`() {
        val usage = client("check-syntax")
        assertThat(usage.exitCode).isEqualTo(2)
        assertThat(Files.readString(stderr)).startsWith("Missing required parameter: '<file>'")
        assertThat(Files.exists(report)).isFalse()

        val failed = client("check-syntax", "unparseable.yaml")
        assertThat(failed.exitCode).isEqualTo(1)
        assertThat(clientErrors()).isEqualTo("The flows could not be checked" + System.lineSeparator())
    }

    @Test
    fun `list-devices lists the devices the engine finds, by platform and by kind of device`() {
        val client = client("list-devices")

        assertWithMessage(Files.readString(stderr)).that(client.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout).lines().map { it.trimEnd() }).containsExactly(
            "Showing local devices. Use 'maestro list-cloud-devices' to list devices available on Maestro Cloud.",
            "",
            "Local Devices",
            "─".repeat(53),
            "Android",
            // In the order the engine found them. A device whose kind is not known is left out.
            "  pixel_tablet   android-34",
            "  pixel_6        android-33, android-35",
            "",
            "Web",
            "  chromium   default",
            "",
        ).inOrder()
        assertThat(engineStarted().arguments).isEmpty()

        Files.delete(report)
        assertThat(client("list-devices", "--platform", "web").exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).doesNotContain("Android")
        assertThat(Files.readString(stdout)).contains("  chromium   default")

        assertThat(client("list-devices", "--platform", "ios").exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).endsWith("No devices found" + System.lineSeparator())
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
    fun `cloud asks the engine about the flows, and sends them and the app to Maestro Cloud`() {
        writeIosApp(dir.resolve("app.zip"), bundleId = "com.example.ios")
        Files.writeString(Files.createDirectories(dir.resolve("flows")).resolve("login.yaml"), "a flow")

        PostHogStandIn().use { cloud ->
            val client = client(
                "cloud", "--api-url", cloud.url, "--api-key", "the-key", "--project-id", "proj_1", "--async",
                "--device-os", "iOS-18-2", "--device-model", "iPhone-16", "-e", "USERNAME=ada",
                "--include-tags", "smoke", "app.zip", "flows",
                postHog = cloud,
                environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString(), "MAESTRO_API_URL" to cloud.url),
            )

            assertWithMessage(Files.readString(stdout) + Files.readString(stderr)).that(client.exitCode).isEqualTo(0)
            // The engine is asked which flows there are and what they need, then whether they are for the app.
            assertThat(engineAsked()).containsExactly("plan", "plan").inOrder()
            val asked = Files.readAllLines(requests)
            asked.forEach {
                assertThat(it).containsMatch(""""flows":\["[^"]*flows"]""")
                assertThat(it).contains(""""include_tags":["smoke"]""")
                assertThat(it).contains(""""env":{"USERNAME":"ada"}""")
                assertThat(it).contains(""""workspace":true""")
            }
            assertThat(asked[0]).doesNotContain("app_id")
            assertThat(asked[1]).contains(""""app_id":"com.example.ios"""")
            val upload = cloud.uploads().single()
            assertThat(upload.project).isEqualTo("proj_1")
            assertThat(upload.authorization).isEqualTo("Bearer the-key")
            // Archives, which name what they hold: the files the engine listed and the configuration it gave.
            assertThat(upload.files.keys).containsExactly("workspace", "app_binary")
            assertThat(upload.files.getValue("workspace")).contains("login.yaml")
            assertThat(upload.files.getValue("workspace")).contains("config.yaml")
            assertThat(upload.files.getValue("app_binary")).contains("Example.app/Info.plist")
            // What the flows run with is the engine's to say. Which device to run on is the cloud's to be asked.
            assertThat(upload.request).containsEntry("env", mapOf("FROM_ENGINE" to "yes"))
            assertThat(upload.request).containsEntry("deviceOs", "iOS-18-2")
            assertThat(upload.request).containsEntry("deviceModel", "iPhone-16")
            assertThat(upload.request).doesNotContainKey("deviceSpec")
            val said = Files.readString(stdout)
            assertThat(said).contains("Evaluating flow(s)...")
            assertThat(said).contains("Uploading Flow(s)...")
            assertThat(said).contains("Upload successful!")
            assertThat(said).contains("App binary id: binary-1")
            assertThat(cloud.events().map { it.name }).containsExactly(
                "maestro_cli_command_run", "cloud_upload_triggered", "cloud_upload_succeeded", "cloud_run_finished",
            ).inOrder()
            // No command of the engine's was run: it was asked, over its API.
            assertThat(Files.exists(report)).isTrue()
            assertThat(engineStarted().arguments).isEmpty()
        }
    }

    @Test
    fun `what the engine finds wrong with an upload is said, and nothing is sent`() {
        writeIosApp(dir.resolve("app.zip"))
        Files.createDirectories(dir.resolve("other-app-flows"))
        Files.createDirectories(dir.resolve("unrunnable-flows"))

        PostHogStandIn().use { cloud ->
            val wrongApp = client(
                "cloud", "--api-url", cloud.url, "--api-key", "the-key", "--project-id", "proj_1", "--async", "app.zip", "other-app-flows",
            )
            assertThat(wrongApp.exitCode).isEqualTo(1)
            assertThat(clientErrors()).isEqualTo("No flows in workspace match app ID" + System.lineSeparator())
            assertThat(Files.readString(stdout)).doesNotContain("Uploading Flow(s)...")

            val unrunnable = client(
                "cloud", "--api-url", cloud.url, "--api-key", "the-key", "--project-id", "proj_1", "--async", "app.zip", "unrunnable-flows",
            )
            assertThat(unrunnable.exitCode).isEqualTo(1)
            // In the engine's words, after the client's.
            assertThat(clientErrors()).isEqualTo(
                "Upload aborted. Received error when evaluating flow(s):\n\n" +
                    "Flow inclusion pattern(s) did not match any Flow files" + System.lineSeparator()
            )
            assertThat(Files.readString(stdout)).doesNotContain("Uploading Flow(s)...")

            assertThat(cloud.uploads()).isEmpty()
        }
    }

    @Test
    fun `what is wrong with the arguments of cloud is the client's to say, and takes no engine`() {
        val nothing = client("cloud")
        assertThat(nothing.exitCode).isEqualTo(2)
        assertThat(Files.readString(stderr)).startsWith("Missing required parameters: '--app-file', '--flows'.")

        val format = client("--device", "emulator-5554", "cloud", "--format", "no-such-format", "app.apk", "flows")
        assertThat(format.exitCode).isEqualTo(2)
        assertThat(Files.readString(stderr)).startsWith("Invalid value for option '--format'")

        assertThat(Files.exists(report)).isFalse()
    }

    @Test
    fun `flows that are not for a browser need an app, which is said once the engine has told what they are`() {
        Files.createDirectories(dir.resolve("flows"))
        Files.createDirectories(dir.resolve("unrunnable-flows"))
        Files.createDirectories(dir.resolve("browser-flows"))

        PostHogStandIn().use { cloud ->
            val noApp = client(
                "cloud", "--api-url", cloud.url, "--api-key", "the-key", "--project-id", "proj_1", "--async", "flows",
                environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString()),
            )
            assertThat(noApp.exitCode).isEqualTo(2)
            assertThat(clientErrors()).startsWith("Missing required parameter for option '--app-file' or '--app-binary-id'")
            assertThat(engineAsked()).containsExactly("plan")

            // Flows that cannot be run are the first thing that is wrong.
            val unrunnable = client("cloud", "--api-url", cloud.url, "--api-key", "the-key", "--project-id", "proj_1", "--async", "unrunnable-flows")
            assertThat(unrunnable.exitCode).isEqualTo(1)
            assertThat(clientErrors()).startsWith("Upload aborted. Received error when evaluating flow(s):")

            // Where a browser's flows start is sent in place of an app.
            Files.writeString(dir.resolve("browser-flows").resolve("search.yaml"), "a flow")
            val browser = client("cloud", "--api-url", cloud.url, "--api-key", "the-key", "--project-id", "proj_1", "--async", "browser-flows")
            assertWithMessage(Files.readString(stdout) + Files.readString(stderr)).that(browser.exitCode).isEqualTo(0)
            assertThat(cloud.uploads().single().files.getValue("app_binary")).isEqualTo("{\n    \"url\": \"https://example.com\"\n}")
        }
    }

    @Test
    fun `test --analyze has the files the engine lists sent to Maestro Cloud, and puts the report with them`() {
        val output = Files.createDirectories(dir.resolve("output")).toRealPath()
        Files.writeString(output.resolve("maestro.log"), "a log")

        PostHogStandIn().use { cloud ->
            val client = client(
                "test", "--analyze", "--api-url", cloud.url, "--api-key", "the-key", "flow.yaml",
                engine = "analysis $output",
            )

            assertWithMessage(Files.readString(stdout) + Files.readString(stderr)).that(client.exitCode).isEqualTo(0)
            val listing = engineStarted().jvmOptions.single { it.startsWith("-Dmaestro.analysisFiles=") }.substringAfter("=")
            // The file was the client's, for as long as the run took.
            assertThat(Files.exists(Paths.get(listing))).isFalse()
            val analysis = cloud.analyses().single()
            assertThat(analysis.authorization).isEqualTo("Bearer the-key")
            @Suppress("UNCHECKED_CAST")
            val logs = analysis.files.getValue("logs") as List<Map<String, Any?>>
            assertThat(logs.single()["data"]).isEqualTo(Base64.getEncoder().encodeToString("a log".toByteArray()))
            val report = output.resolve("insights-report.html")
            assertThat(Files.readString(report)).isEqualTo("<html>the report</html>")
            assertThat(Files.readString(stdout)).contains("The analysis is at file://$report")
        }
    }

    @Test
    fun `a run that did not get to its end is not analysed, and exits as the engine did`() {
        PostHogStandIn().use { cloud ->
            val client = client("test", "--analyze", "--api-url", cloud.url, "--api-key", "the-key", "flow.yaml", engine = "exit 1")

            assertThat(client.exitCode).isEqualTo(1)
            assertThat(engineStarted().jvmOptions.count { it.startsWith("-Dmaestro.analysisFiles=") }).isEqualTo(1)
            assertThat(cloud.analyses()).isEmpty()
            assertThat(Files.readString(stdout)).isEmpty()
        }
    }

    @Test
    fun `a first run is told that runs can be analysed, once and after what it asked for`() {
        val firstRun = mapOf("MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED" to "false")

        client("bugreport", environment = firstRun)
        val said = Files.readString(stdout)
        assertThat(said).contains("Try out our new Analyze with Ai feature.")
        assertThat(said.indexOf("Try out our new Analyze")).isGreaterThan(said.indexOf("Please open an issue on GitHub"))

        client("bugreport", environment = firstRun)
        assertThat(Files.readString(stdout)).doesNotContain("Try out our new Analyze with Ai feature.")
    }

    @Test
    fun `a run that was not asked to be analysed is told of no file`() {
        client("test", "flow.yaml")

        assertThat(engineStarted().jvmOptions.filter { it.startsWith("-Dmaestro.analysisFiles=") }).isEmpty()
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
        client("test", "flow.yaml", engine = "cat", stdin = "first line\nsecond line\n")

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
    fun `a system property of JAVA_OPTS or MAESTRO_OPTS holds for the client too`() {
        val elsewhere = dir.resolve("another home")
        val tokenThere = elsewhere.resolve(".mobiledev").resolve("authtoken")
        Files.createDirectories(tokenThere.parent)
        Files.writeString(tokenThere, "a-token")
        Files.createDirectories(token.parent)
        Files.writeString(token, "a-token")

        PostHogStandIn().use { postHog ->
            val client = client(
                "logout",
                // No analytics: the address of the stand-in is only where the client asks who the token is.
                environment = mapOf("MAESTRO_OPTS" to "-Xshare:auto \"-Duser.home=$elsewhere\"", "MAESTRO_API_URL" to postHog.url),
            )

            assertWithMessage(Files.readString(stderr)).that(client.exitCode).isEqualTo(0)
            // The home the user named is the one the client signed out of.
            assertThat(Files.exists(tokenThere)).isFalse()
            assertThat(Files.exists(token)).isTrue()
        }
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

    /** The methods the engine's API was asked for, in order. */
    private fun engineAsked(): List<String> =
        Files.readAllLines(requests).map { Regex("\"method\":\"([a-z_]+)\"").find(it)!!.groupValues[1] }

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
    private fun jsonText(text: String): String = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    /** What the client wrote to stderr itself: the fake engine's API greets on stdout, which the client passes on there. */
    private fun clientErrors(): String =
        Files.readString(stderr).removePrefix("Fake engine, ready when you are" + System.lineSeparator())

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out waiting" }
            Thread.sleep(50)
        }
    }

    private companion object {
        /** What tells Maestro that a CI system is running it. See CiUtils. */
        val CI_VARIABLES = setOf(
            "MDEV_CI", "APPVEYOR", "BITBUCKET_BUILD_NUMBER", "BITRISE_IO", "BUILDKITE", "CIRCLECI", "CIRRUS_CI", "DRONE",
            "GITHUB_ACTIONS", "GITLAB_CI", "JENKINS_HOME", "TEAMCITY_VERSION", "TF_BUILD", "CI",
        )
    }
}
