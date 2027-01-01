package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.unmockkObject
import maestro.cli.PretendingFlowExecutor
import maestro.cli.maestroCommandLine
import maestro.cli.report.TestDebugReporter
import maestro.cli.session.MaestroSessionManager.MaestroSession
import maestro.cli.util.CiUtils
import maestro.cli.util.WorkingDirectory
import maestro.device.Device
import maestro.device.DeviceSpec
import maestro.device.Platform
import maestro.flowexecutor.contract.FlowExecutor
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import maestro.flowrunner.FlowResult
import maestro.flowrunner.FlowSuite
import maestro.flowrunner.FlowSuiteListener
import maestro.flowrunner.FlowSuiteResult
import maestro.flowrunner.FlowSuiteRunner
import org.jline.jansi.Ansi
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import picocli.CommandLine
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.seconds

/**
 * Runs `maestro test` from its arguments to its exit code, with an executor that reads real flow files and
 * only pretends to execute them, and no device.
 */
class TestCommandRunTest {

    /**
     * @property output what the run printed on standard output.
     * @property errors what it printed on standard error: the message of what was thrown, and a stack trace
     * when that was not an error meant for the user.
     */
    private class Outcome(val exitCode: Int, val output: String, val errors: String) {
        /** The error as the user reads it. */
        val error: String get() = errors.trim()
    }

    @TempDir
    lateinit var temp: Path

    private lateinit var workspace: Path
    private lateinit var debugOutput: Path
    private lateinit var originalOut: PrintStream
    private lateinit var originalBaseDir: File
    private var ansiWasEnabled = true

    private val executor = PretendingFlowExecutor()
    private val pixel = Device.Connected("emulator-5554", DeviceSpec.Android.DEFAULT, "Pixel 9", Platform.ANDROID, Device.DeviceType.EMULATOR)
    private var connectedDevices = listOf(pixel)
    private val sessionsOpenedOn = mutableListOf<String>()

    @BeforeEach
    fun setUp() {
        workspace = Files.createDirectories(temp.resolve("workspace"))
        debugOutput = Files.createDirectories(temp.resolve("debug"))
        originalOut = System.out
        originalBaseDir = WorkingDirectory.baseDir
        WorkingDirectory.baseDir = workspace.toFile()
        ansiWasEnabled = Ansi.isEnabled()

        // The run must not reach outside the test: no log files, and no state kept between runs. The build
        // turns analytics off for every test.
        mockkObject(TestDebugReporter, CiUtils)
        every { CiUtils.getCiProvider() } returns "test"
        every { TestDebugReporter.install(any(), any(), any()) } just runs
        every { TestDebugReporter.updateTestOutputDir(any()) } just runs
        every { TestDebugReporter.getDebugOutputPath() } returns debugOutput
        every { TestDebugReporter.deleteOldFiles(any()) } just runs
    }

    @AfterEach
    fun tearDown() {
        System.setOut(originalOut)
        WorkingDirectory.baseDir = originalBaseDir
        Ansi.setEnabled(ansiWasEnabled)
        unmockkObject(TestDebugReporter, CiUtils)
    }

    private fun flow(path: String, name: String? = null, tags: List<String> = emptyList(), commands: String = "- launchApp\n- tapOn: Continue\n"): Path {
        val config = buildString {
            append("appId: com.example\n")
            name?.let { append("name: $it\n") }
            if (tags.isNotEmpty()) append("tags:\n" + tags.joinToString("") { "  - $it\n" })
        }
        return file(path, "$config---\n$commands")
    }

    private fun file(path: String, content: String): Path {
        val file = workspace.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, content)
    }

    /**
     * Runs `maestro test` with the command line `maestro` itself builds, so a command that throws is printed
     * and turned into an exit code by the same code a user's run goes through.
     */
    private fun maestroTest(vararg args: String, runner: FlowSuiteRunner? = null, onApiKey: (String?) -> Unit = {}): Outcome {
        val commandLine = maestroCommandLine()
        val command = commandLine.subcommands.getValue("test").getCommand<TestCommand>()
        command.executorFor = { apiKey ->
            onApiKey(apiKey)
            executor
        }
        command.listConnectedDevices = { connectedDevices }
        command.withSession = { deviceId, _, _, block ->
            sessionsOpenedOn += deviceId
            block(MaestroSession(maestro = mockk(relaxed = true), device = pixel))
        }
        runner?.let { command.runner = it }

        val printed = ByteArrayOutputStream()
        val errors = StringWriter()
        commandLine.setErr(PrintWriter(errors, true))
        System.setOut(PrintStream(printed))
        val exitCode = try {
            commandLine.execute("test", "--no-ansi", *args)
        } finally {
            System.setOut(originalOut)
        }
        return Outcome(exitCode, printed.toString(), errors.toString())
    }

    private fun executedFlows() = executor.executed.map { it.first.path.fileName.toString() }

    @Test
    fun `one flow is shown command by command and passes`() {
        // Given
        val login = flow("login.yaml", name = "Log in")

        // When
        val outcome = maestroTest(login.toString(), "-e", "USERNAME=someone")

        // Then
        assertThat(outcome.exitCode).isEqualTo(0)
        assertThat(outcome.output).contains(" > Flow Log in\n")
        assertThat(outcome.output).contains("Launch app \"com.example\"... COMPLETED\n")
        assertThat(outcome.output).contains("Tap on \"Continue\"... COMPLETED\n")
        assertThat(outcome.output).doesNotContain("Debug output")
        assertThat(sessionsOpenedOn).containsExactly("emulator-5554")

        val (flowFile, options) = executor.executed.single()
        assertThat(flowFile.workspaceRoot).isEqualTo(workspace)
        assertThat(options.outputDir).isEqualTo(debugOutput.resolve("Log in"))
        assertThat(options.outputDir.exists()).isTrue()
        assertThat(options.env).containsAtLeast("USERNAME", "someone", "MAESTRO_DEVICE_UDID", "emulator-5554", "MAESTRO_SHARD_ID", "1")
    }

    @Test
    fun `one flow that fails prints why and where its output is, and exits with 1`() {
        // Given
        val login = flow("login.yaml")
        executor.failing = setOf("login")

        // When
        val outcome = maestroTest(login.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(1)
        assertThat(outcome.output).contains("Tap on \"Continue\"... FAILED\n")
        assertThat(outcome.output).contains("Assertion is false: login works\n")
        assertThat(outcome.output).contains("Check the screen\n")
        assertThat(outcome.output).contains("==== Debug output (logs & screenshots) ====")
        assertThat(outcome.output).contains(debugOutput.toString())
    }

    @Test
    fun `a flow's root is the nearest folder above it with a config, and the config does not choose flows for one file`() {
        // Given
        file("flows/config.yaml", "includeTags:\n  - never\n")
        val login = flow("flows/auth/login.yaml")

        // When
        val outcome = maestroTest(login.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(0)
        assertThat(executor.executed.single().first.workspaceRoot).isEqualTo(workspace.resolve("flows"))
    }

    @Test
    fun `a folder is shown one line a flow, and fails when one of its flows fails`() {
        // Given
        flow("login.yaml", name = "Log in")
        flow("checkout.yaml")
        executor.failing = setOf("checkout")

        // When
        val outcome = maestroTest(workspace.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(1)
        assertThat(outcome.output).contains("Waiting for flows to complete...")
        assertThat(outcome.output).containsMatch("\\[Passed] Log in \\(\\d+(ms|s)\\)\n")
        assertThat(outcome.output).containsMatch("\\[Failed] checkout \\(\\d+(ms|s)\\) \\(Assertion is false: checkout works\\)\n")
        assertThat(outcome.output).contains("1/2 Flow Failed")
        assertThat(outcome.output).doesNotContain("Launch app")
        assertThat(executor.executed.map { it.first.workspaceRoot }.distinct()).containsExactly(workspace)
        assertThat(executor.executed.map { it.second.outputDir }).containsExactly(
            debugOutput.resolve("Log in"),
            debugOutput.resolve("checkout"),
        )
    }

    @Test
    fun `a folder whose flows all pass exits with 0`() {
        // Given
        flow("login.yaml")
        flow("checkout.yaml")

        // When
        val outcome = maestroTest(workspace.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(0)
        assertThat(outcome.output).containsMatch("2/2 Flows Passed in \\d+(ms|s)")
    }

    @Test
    fun `one flow with a report format is shown as a suite and written to the report`() {
        // Given
        val login = flow("login.yaml", name = "Log in", tags = listOf("smoke"))
        val report = temp.resolve("report.xml")

        // When
        val outcome = maestroTest("--format", "junit", "--output", report.toString(), "--test-suite-name", "Nightly", login.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(0)
        assertThat(outcome.output).containsMatch("\\[Passed] Log in")
        val xml = report.readText()
        assertThat(xml).contains("<testsuite name=\"Nightly\" device=\"Pixel 9\" tests=\"1\" failures=\"0\"")
        assertThat(xml).contains("<testcase id=\"Log in\" name=\"Log in\" classname=\"Log in\" file=\"login.yaml\"")
        assertThat(xml).contains("<property name=\"tags\" value=\"smoke\"/>")
    }

    @Test
    fun `a failed flow is a failure in the report, with the message of the command that failed`() {
        // Given
        flow("checkout.yaml")
        executor.failing = setOf("checkout")
        val report = temp.resolve("report.xml")

        // When
        val outcome = maestroTest("--format", "junit", "--output", report.toString(), workspace.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(1)
        assertThat(report.readText()).contains("<failure>Assertion is false: checkout works</failure>")
    }

    @Test
    fun `the detailed HTML report lists each flow's commands`() {
        // Given
        flow("login.yaml")
        val report = temp.resolve("report.html")

        // When
        maestroTest("--format", "html-detailed", "--output", report.toString(), workspace.toString())

        // Then
        val html = report.readText()
        assertThat(html).contains("1. Launch app &quot;com.example&quot;")
        assertThat(html).contains("2. Tap on &quot;Continue&quot;")
    }

    @Test
    fun `a folder's config chooses the flows, with the tags given on the command line added to its own`() {
        // Given
        file("config.yaml", "flows:\n  - \"*\"\n  - \"auth/*\"\nexcludeTags:\n  - wip\n")
        flow("login.yaml", tags = listOf("smoke"))
        flow("auth/signup.yaml", tags = listOf("smoke"))
        flow("auth/reset.yaml", tags = listOf("smoke", "wip"))
        flow("settings.yaml", tags = listOf("slow"))
        flow("deep/down/ignored.yaml", tags = listOf("smoke"))

        // When
        val outcome = maestroTest("--include-tags", "smoke", workspace.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(0)
        assertThat(executedFlows()).containsExactly("login.yaml", "signup.yaml")
    }

    @Test
    fun `the config named with --config applies in place of the folder's own`() {
        // Given
        file("config.yaml", "includeTags:\n  - never\n")
        val other = file("../other-config.yaml", "includeTags:\n  - smoke\n")
        flow("login.yaml", tags = listOf("smoke"))
        flow("settings.yaml", tags = listOf("slow"))

        // When
        val outcome = maestroTest("--config", other.toString(), workspace.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(0)
        assertThat(executedFlows()).containsExactly("login.yaml")
    }

    @Test
    fun `ordered flows run first and in order, and the rest of them stop after a failure when the config says so`() {
        // Given
        file("config.yaml", "executionOrder:\n  continueOnFailure: false\n  flowsOrder:\n    - second\n    - first\n    - third\n")
        flow("a.yaml", name = "first")
        flow("b.yaml", name = "second")
        flow("c.yaml", name = "third")
        flow("d.yaml", name = "unordered")
        executor.failing = setOf("first")

        // When
        val outcome = maestroTest(workspace.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(1)
        assertThat(executedFlows()).containsExactly("b.yaml", "a.yaml", "d.yaml").inOrder()
        assertThat(outcome.output).contains("Flow first failed and continueOnFailure is set to false, aborting running sequential Flows")
        assertThat(outcome.output).contains("1/3 Flow Failed")
    }

    @Test
    fun `an execution order that cannot be followed is an error in one message, and nothing runs`() {
        // Given
        file("config.yaml", "executionOrder:\n  flowsOrder:\n    - missing\n    - login\n")
        flow("login.yaml")

        // When
        val outcome = maestroTest(workspace.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(1)
        assertThat(outcome.errors).doesNotContain("The stack trace was:")
        assertThat(outcome.error).isEqualTo("Could not find flows needed for execution in order: missing")
        assertThat(executor.executed).isEmpty()
        assertThat(sessionsOpenedOn).isEmpty()
    }

    @Test
    fun `flows that do not load are all named before anything runs`() {
        // Given
        flow("login.yaml")
        flow("broken.yaml", commands = "- notACommand\n")
        flow("also_broken.yaml", commands = "- tapOn:\n    nonsense: true\n")

        // When
        val outcome = maestroTest(workspace.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(1)
        assertThat(outcome.errors).doesNotContain("The stack trace was:")
        assertThat(outcome.error).contains("2 flows do not load")
        assertThat(outcome.error).contains("broken.yaml")
        assertThat(outcome.error).contains("also_broken.yaml")
        assertThat(executor.executed).isEmpty()
        assertThat(sessionsOpenedOn).isEmpty()
    }

    @Test
    fun `a flow that refers to a file outside its workspace does not load, and the error says where the workspace is`() {
        // Given
        file("shared/login.yaml", "appId: com.example\n---\n- launchApp\n")
        file("flows/config.yaml", "flows:\n  - \"*\"\n")
        val checkout = flow("flows/checkout.yaml", commands = "- runFlow: ../shared/login.yaml\n")

        // When
        val outcome = maestroTest(checkout.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(1)
        assertThat(outcome.errors).doesNotContain("The stack trace was:")
        assertThat(outcome.error).contains("${workspace.resolve("flows/checkout.yaml")}:3:3")
        assertThat(outcome.error).contains("../shared/login.yaml")
        assertThat(outcome.error)
            .endsWith("The workspace root is ${workspace.resolve("flows")}. A flow can only refer to files inside it.")
        assertThat(executor.executed).isEmpty()
    }

    @Test
    fun `one flow file that does not load prints the problem and its place on one line`() {
        // Given
        val broken = flow("broken.yaml", commands = "- launchApp\n- notACommand: x\n")

        // When
        val outcome = maestroTest(broken.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(1)
        assertThat(outcome.error).isEqualTo("Invalid Command: notACommand at $broken:4:14")
        assertThat(executor.executed).isEmpty()
        assertThat(sessionsOpenedOn).isEmpty()
    }

    @Test
    fun `one flow file with a report format that does not load prints the same line`() {
        // Given
        val broken = flow("broken.yaml", commands = "- launchApp\n- notACommand: x\n")

        // When
        val outcome = maestroTest("--format", "junit", "--output", temp.resolve("report.xml").toString(), broken.toString())

        // Then
        assertThat(outcome.exitCode).isEqualTo(1)
        assertThat(outcome.error).isEqualTo("Invalid Command: notACommand at $broken:4:14")
    }

    @Test
    fun `the key given with --api-key is the one the executor is made with`() {
        // Given
        val login = flow("login.yaml").toString()
        val keys = mutableListOf<String?>()

        // When
        maestroTest("--api-key", "key-from-the-command-line", login) { keys += it }
        maestroTest("--api-key", "key-from-the-command-line", "--format", "junit", "--output", temp.resolve("r.xml").toString(), login) { keys += it }

        // Then
        assertThat(keys).containsExactly("key-from-the-command-line", "key-from-the-command-line")
    }

    @Test
    fun `a path that does not exist, tags that select nothing and a folder with no flows are each an error`() {
        flow("login.yaml", tags = listOf("smoke"))
        Files.createDirectories(workspace.resolve("empty"))

        val missing = maestroTest(workspace.resolve("nothere.yaml").toString())
        val noTags = maestroTest("--include-tags", "nope", workspace.toString())
        val empty = maestroTest(workspace.resolve("empty").toString())

        assertThat(missing.errors).doesNotContain("The stack trace was:")
        assertThat(missing.error).isEqualTo("Flow path does not exist: ${workspace.resolve("nothere.yaml")}")
        assertThat(noTags.errors).doesNotContain("The stack trace was:")
        assertThat(noTags.error).startsWith("Include / Exclude tags did not match any Flows:")
        assertThat(empty.errors).doesNotContain("The stack trace was:")
        assertThat(empty.error).startsWith("Flow directories do not contain any Flow files:")
        assertThat(executor.executed).isEmpty()
    }

    @Test
    fun `two flows with the same name each get an output folder of their own`() {
        // Given
        flow("a.yaml", name = "Same")
        flow("b.yaml", name = "Same")

        // When
        maestroTest(workspace.toString())

        // Then
        assertThat(executor.executed.map { it.second.outputDir }).containsExactly(
            debugOutput.resolve("Same"),
            debugOutput.resolve("Same-2"),
        )
    }

    @Test
    fun `an option that was removed is an error that names it, and nothing runs`() {
        val login = flow("login.yaml").toString()
        val removed = listOf(
            "--shards" to arrayOf("--shards", "2"),
            "--shards" to arrayOf("-s", "2"),
            "--shard-split" to arrayOf("--shard-split", "2"),
            "--shard-all" to arrayOf("--shard-all", "2"),
            "--continuous" to arrayOf("--continuous"),
            "--continuous" to arrayOf("-c"),
            "--analyze" to arrayOf("--analyze"),
        )

        removed.forEach { (name, args) ->
            val outcome = maestroTest(*args, login)

            assertThat(outcome.exitCode).isEqualTo(1)
            assertThat(outcome.errors).doesNotContain("The stack trace was:")
            assertThat(outcome.error).isEqualTo("The $name option was removed in this version of Maestro.")
        }
        assertThat(executor.executed).isEmpty()
        assertThat(sessionsOpenedOn).isEmpty()
    }

    @Test
    fun `a removed option is not offered in the help`() {
        val usage = CommandLine(TestCommand()).usageMessage

        listOf("--shards", "--shard-split", "--shard-all", "--continuous", "--analyze", "--api-url").forEach {
            assertThat(usage).doesNotContain(it)
        }
        assertThat(usage).contains("--api-key")
    }

    @Test
    fun `a list of devices is an error, and nothing runs`() {
        // Given
        val login = flow("login.yaml").toString()

        // When
        val outcome = maestroTest("--device", "emulator-5554,emulator-5556", login)

        // Then
        assertThat(outcome.exitCode).isEqualTo(1)
        assertThat(outcome.errors).doesNotContain("The stack trace was:")
        assertThat(outcome.error)
            .isEqualTo("--device takes one device ID. Running on several devices at once was removed in this version of Maestro.")
        assertThat(outcome.error.lines()).hasSize(1)
        assertThat(executor.executed).isEmpty()
    }

    @Test
    fun `runs on the device that was asked for, and fails when it is not connected`() {
        // Given
        val login = flow("login.yaml").toString()
        val other = pixel.copy(instanceId = "emulator-5556")
        connectedDevices = listOf(pixel, other)

        // When
        val connected = maestroTest("--device", "emulator-5556", login)
        val notConnected = maestroTest("--device", "emulator-9999", login)

        // Then
        assertThat(connected.exitCode).isEqualTo(0)
        assertThat(sessionsOpenedOn).containsExactly("emulator-5556")
        assertThat(executor.executed.single().second.env).containsEntry("MAESTRO_DEVICE_UDID", "emulator-5556")
        assertThat(notConnected.errors).doesNotContain("The stack trace was:")
        assertThat(notConnected.error).isEqualTo("Device emulator-9999 was requested, but it is not connected.")
    }

    @Test
    fun `fails when no device is connected`() {
        // Given
        val login = flow("login.yaml").toString()
        connectedDevices = emptyList()

        // When
        val outcome = maestroTest(login)

        // Then
        assertThat(outcome.exitCode).isEqualTo(1)
        assertThat(outcome.errors).doesNotContain("The stack trace was:")
        assertThat(executor.executed).isEmpty()
    }

    @Test
    fun `hands the runner the suite the config asks for, and exits by what the runner reports`() {
        // Given
        file("config.yaml", "executionOrder:\n  continueOnFailure: false\n  flowsOrder:\n    - first\n")
        flow("a.yaml", name = "first")
        flow("b.yaml", name = "other")
        var suiteGiven: FlowSuite? = null
        val runner = object : FlowSuiteRunner {
            override suspend fun <Device> run(
                suite: FlowSuite,
                executor: FlowExecutor<Device>,
                device: Device,
                optionsFor: (FlowFile) -> FlowOptions,
                listeners: List<FlowSuiteListener>,
            ): FlowSuiteResult {
                suiteGiven = suite
                val result = FlowSuiteResult(suite.flows.map { FlowResult.Executed(it, it.id, Verdict.Passed, null, 1.seconds) })
                listeners.forEach { it.onSuiteFinished(maestro.flowrunner.SuiteFinished(result)) }
                return result
            }
        }

        // When
        val outcome = maestroTest(workspace.toString(), runner = runner)

        // Then
        assertThat(outcome.exitCode).isEqualTo(0)
        assertThat(suiteGiven!!.orderedFlows.map { it.id }).containsExactly("a.yaml")
        assertThat(suiteGiven!!.orderedFlowsContinueOnFailure).isFalse()
        assertThat(suiteGiven!!.otherFlows.map { it.id }).containsExactly("b.yaml")
        assertThat(executor.executed).isEmpty()
    }
}
