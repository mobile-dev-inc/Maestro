package maestro.cli

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.cli.analytics.CommandArgsSanitizer
import maestro.cli.analytics.PostHogStandIn
import maestro.cli.cloud.writeIosApp
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Files
import java.nio.file.Paths
import java.util.Properties
import java.util.concurrent.TimeUnit

/** What the client does with a command line, and with the engine it stands in front of. See [ClientProcess]. */
class ClientProcessTest : ClientProcess() {

    private val version = ClientProcessTest::class.java.classLoader.getResourceAsStream("version.properties")!!
        .use { Properties().apply { load(it) } }
        .getProperty("version")

    @Test
    fun `the engine gets its command with every argument as it was given`() {
        val arguments = listOf(
            "record", "hello world", "", "-e", """A={"a": 1}""", "--config", "*.yaml", "--debug-output", """C:\dir\""",
            "--apple-team-id", "it's", "-e", "B=${'$'}HOME `x`", "-e", "C=a\tb", "--env=x=y z",
        )

        val client = client(*arguments.toTypedArray())

        assertThat(client.exitCode).isEqualTo(0)
        assertThat(engineStarted().arguments).containsExactlyElementsIn(arguments).inOrder()
    }

    @Test
    fun `a command of the engine's goes to the engine wherever it comes, and whatever else is said`() {
        for (arguments in listOf(
            listOf("--verbose", "--device", "emulator-5554", "-p", "android", "record", "flow.yaml"),
            listOf("record", "mcp", "--local"),
            listOf("record", "--debug-output", "mcp", "flow.yaml"),
            listOf("query", "id", "search"),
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
            listOf("record"),
            listOf("record", "--no-such-option", "flow.yaml"),
            listOf("query", "--no-such-option"),
        )) {
            val client = client(*arguments.toTypedArray(), engine = "exit 2")

            assertThat(client.exitCode).isEqualTo(2)
            assertThat(engineStarted().arguments).containsExactlyElementsIn(arguments).inOrder()
            assertThat(Files.readString(stderr)).isEmpty()
            Files.delete(report)
        }
    }

    @Test
    fun `what is wrong with the arguments of a command the client runs is the client's to say`() {
        val usage = "Usage: maestro test [-ch] [--analyze]"
        for ((arguments, error) in listOf(
            listOf("test") to listOf("Missing required parameter: '<flowFiles>'", usage),
            listOf("test", "--no-such-option", "flow.yaml") to listOf("Unknown option: '--no-such-option'", "Possible solutions: --no-color, --no-ansi"),
            listOf("test", "--shard-all", "not a number", "flow.yaml") to
                listOf("Invalid value for option '--shard-all': 'not a number' is not an int", usage),
        )) {
            val client = client(*arguments.toTypedArray(), engine = "exit 5")

            assertThat(client.exitCode).isEqualTo(2)
            assertThat(Files.readString(stderr)).startsWith(error.joinToString(System.lineSeparator()))
            assertThat(Files.readString(stdout)).isEmpty()
            assertThat(Files.exists(report)).isFalse()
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
    fun `what the client says after a command is not coloured where stdout is no terminal`() {
        // Whoever answered: the client itself, or the engine.
        for (arguments in listOf(listOf("--version"), listOf("record", "flow.yaml"))) {
            val client = client(*arguments.toTypedArray(), environment = mapOf("MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED" to "false"))

            assertThat(client.exitCode).isEqualTo(0)
            val said = Files.readString(stdout)
            assertThat(said).contains("Try out our new Analyze with Ai feature.")
            assertThat(said).doesNotContain("\u001B")
            // It is said once, to someone who has not seen it.
            dir.resolve("state").toFile().deleteRecursively()
        }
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
    fun `start-device has the engine start a device like the one asked for`() {
        val client = client(
            "--driver-host-port", "7010", "start-device", "--platform", "android", "--device-model", "pixel_7",
            "--device-os", "android-34", "--device-locale", "de_DE", "--force-create",
            environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString()),
        )

        assertWithMessage(Files.readString(stderr)).that(client.exitCode).isEqualTo(0)
        // What was asked for goes as the engine's own, and names no device: there is none yet.
        assertThat(Files.readAllLines(requests).single()).contains(
            """"method":"start_device","params":{"options":{"platform":"android","device_model":"pixel_7","device_os":"android-34",""" +
                """"device_locale":"de_DE","force_create":true,"driver_host_port":7010}}"""
        )
        // The engine keeps a log of it, where the runs of flows keep theirs.
        assertThat(engineStarted().arguments.first()).isEqualTo("--logs")
        assertThat(engineStarted().arguments[1]).startsWith(dir.resolve("state").resolve("maestro").resolve("tests").toString())
    }

    @Test
    fun `start-device asks before a system image is installed, installs it at the terminal, and has the engine go on`() {
        val image = dir.resolve("image-installed")
        val environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString(), "FAKE_ENGINE_IMAGE" to image.toString())

        val agreed = client("start-device", "--platform", "android", "--device-os", "android-99", stdin = "Yes\n", environment = environment)

        assertWithMessage(Files.readString(stderr)).that(agreed.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout).lines().filter { it.isNotBlank() }).containsExactly(
            "The required system image system-images;android-99;google_apis;x86_64 is not installed.",
            "Would you like to install it? y/n",
            "Attempting to install system-images;android-99;google_apis;x86_64 via Android SDK Manager...",
            // The installation has the terminal.
            "Installing the fake image",
        ).inOrder()
        assertThat(Files.exists(image)).isTrue()
        // Asked again, the engine finds the image and starts the device.
        assertThat(engineAsked()).containsExactly("start_device", "start_device").inOrder()
    }

    @Test
    fun `start-device installs nothing unasked, and says how to`() {
        val image = dir.resolve("image-installed")
        val environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString(), "FAKE_ENGINE_IMAGE" to image.toString())

        // Whoever says no, or nothing at all.
        for (answer in listOf("n\n", "")) {
            val declined = client("start-device", "--platform", "android", "--device-os", "android-99", stdin = answer, environment = environment)

            assertThat(declined.exitCode).isEqualTo(1)
            val said = clientErrors().lines()
            assertThat(said.first()).isEqualTo("To install the system image manually, you can run this command:")
            // The command as it is typed: the program, then each of its arguments in quotes.
            assertThat(said[1]).endsWith(" \"install\" \"$image\"")
            assertThat(said[1]).doesNotMatch("^\".*")
            assertThat(Files.exists(image)).isFalse()
            assertThat(engineAsked()).containsExactly("start_device")
            Files.delete(requests)
        }
    }

    @Test
    fun `an installation that fails is said, with how to do it by hand`() {
        // The fake engine's installer cannot make its file where there is no folder for it.
        val environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString(), "FAKE_ENGINE_IMAGE" to dir.resolve("no-folder").resolve("image").toString())

        val client = client("start-device", "--platform", "android", "--device-os", "android-99", stdin = "y\n", environment = environment)

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(Files.readString(stderr))
            .contains("Unable to install required dependencies. You can install the system image manually by running this command:")
        assertThat(engineAsked()).containsExactly("start_device")
    }

    @Test
    fun `what is wrong with the arguments of start-device takes no engine to say`() {
        assertThat(client("start-device").exitCode).isEqualTo(2)
        assertThat(Files.readString(stderr)).startsWith("Missing required option: '--platform=<platform>'")
        assertThat(Files.exists(report)).isFalse()

        assertThat(client("start-device", "--platform", "symbian").exitCode).isEqualTo(1)
        assertThat(Files.readString(stderr)).startsWith("Unknown platform: 'symbian'. Must be one of: Android, iOS, Web")
        assertThat(Files.exists(report)).isFalse()

        assertThat(client("start-device", "--platform", "android", environment = mapOf("WSL_DISTRO_NAME" to "Ubuntu")).exitCode).isEqualTo(1)
        assertThat(Files.readString(stderr)).startsWith("This command is not supported in Windows WSL.")
        assertThat(Files.exists(report)).isFalse()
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
            assertThat(client("-p", "android", "record", "flow.yaml", engine = "exit 1", postHog = postHog).exitCode).isEqualTo(1)

            assertThat(postHog.events().map { it.name })
                .containsExactly("maestro_cli_command_run", "maestro_cli_record_start", "maestro_cli_record_finished")
            val finished = postHog.event("maestro_cli_record_finished").properties
            assertThat(finished).containsAtLeast("status", "ERROR", "commandStringUsed", CommandArgsSanitizer.sanitize(arrayOf("-p", "android", "record", "flow.yaml")))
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
            client("record", "flow.yaml", postHog = postHog, environment = mapOf("MAESTRO_CLI_NO_ANALYTICS" to "1"))

            assertThat(Files.readString(stdout)).isEmpty()
            assertThat(postHog.events()).isEmpty()
        }
    }

    @Test
    fun `the engine writes to the client's stdout and stderr`() {
        client("record", "flow.yaml", engine = "say hi")

        assertThat(Files.readString(stdout).trim()).isEqualTo("out: hi")
        assertThat(Files.readString(stderr).trim()).isEqualTo("err: hi")
    }

    @Test
    fun `the engine reads the client's stdin`() {
        client("record", "flow.yaml", engine = "cat", stdin = "first line\nsecond line\n")

        assertThat(Files.readString(stdout)).isEqualTo("first line\nsecond line\n")
    }

    @Test
    fun `the client exits with the engine's exit code`() {
        assertThat(client("record", "flow.yaml", engine = "exit 0").exitCode).isEqualTo(0)
        assertThat(client("record", "flow.yaml", engine = "exit 7").exitCode).isEqualTo(7)
    }

    @Test
    fun `the engine runs in the directory the client was started in`() {
        client("record", "flow.yaml")

        assertThat(Paths.get(engineStarted().workingDirectory).toRealPath()).isEqualTo(dir.toRealPath())
    }

    @Test
    fun `the engine gets its own JVM options, then JAVA_OPTS, then MAESTRO_OPTS`() {
        client("record", "flow.yaml", environment = mapOf("JAVA_OPTS" to "-Dfrom.java=1 -Dspaced=\"a b\"", "MAESTRO_OPTS" to "-Dfrom.maestro=2"))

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

        val client = client("record", "flow.yaml")

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(Files.readString(stderr)).contains("This Maestro installation is incomplete")
        assertThat(Files.readString(stderr)).contains(engineDir.toString())
        assertThat(Files.readString(stdout)).isEmpty()
    }

    @Test
    @DisabledOnOs(OS.WINDOWS, disabledReason = "Windows has no signal to send to one process")
    fun `a client told to stop tells the engine, and stays until the engine has shut down`() {
        val stopped = dir.resolve("engine-stopped.txt")
        val client = start("record", "flow.yaml", engine = "wait $stopped")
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
        val underPerl = start("record", "flow.yaml", engine = "wait $stopped", under = perl)
        waitUntil { Files.exists(stdout) && Files.readString(stdout).contains("ready") }
        val client = underPerl.children().findFirst().get()
        val engine = client.children().findFirst().get()

        assertThat(ProcessBuilder("kill", "-INT", client.pid().toString()).start().waitFor()).isEqualTo(0)

        assertThat(underPerl.waitFor(30, TimeUnit.SECONDS)).isTrue()
        assertThat(Files.readString(stdout).lines().last()).isEqualTo("2")
        assertThat(engine.isAlive).isFalse()
        assertThat(Files.exists(stopped)).isTrue()
    }
}
