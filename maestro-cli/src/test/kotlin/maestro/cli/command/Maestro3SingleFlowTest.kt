package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.utils.TempFileHandler
import maestro.utils.artifacts.ArtifactManifest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import picocli.CommandLine
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class Maestro3SingleFlowTest {

    private val tempFiles = TempFileHandler()
    private val dir: Path = tempFiles.createTempDirectory("maestro3-opt-in").toPath().toRealPath()
    private val outputRoot: Path = dir.resolve("out")

    @AfterEach fun cleanUp() = tempFiles.close()

    private fun flow(relativePath: String = "flow.yaml"): Path =
        dir.resolve(relativePath).also {
            it.parent.createDirectories()
            it.writeText("appId: com.example.app\n---\n- launchApp\n")
        }

    private fun plan(
        flow: Path = flow(),
        platform: String? = "android",
        udid: String? = null,
        env: Map<String, String> = emptyMap(),
        home: Path = dir.resolve("no-such-home"),
    ): Maestro3Plan = planMaestro3(Maestro3Request(flow, platform, udid, env, outputRoot, home))

    private fun run(plan: Maestro3Plan): Maestro3Plan.Run {
        assertThat((plan as? Maestro3Plan.Refuse)?.message).isNull()
        return plan as Maestro3Plan.Run
    }

    private fun refusal(plan: Maestro3Plan): String {
        assertThat(plan).isInstanceOf(Maestro3Plan.Refuse::class.java)
        return (plan as Maestro3Plan.Refuse).message
    }

    @Test fun `a directory is refused`() {
        val message = refusal(plan(flow = dir))
        assertThat(message).contains("--maestro-3 runs one flow file")
        assertThat(message).contains(dir.toString())
    }

    @Test fun `a platform other than android or ios is refused`() {
        val message = refusal(plan(platform = "web"))
        assertThat(message).contains("web")
        assertThat(message).contains("android")
        assertThat(message).contains("ios")
    }

    @Test fun `no platform is refused`() {
        val message = refusal(plan(platform = null))
        assertThat(message).contains("--platform")
        assertThat(message).contains("android")
        assertThat(message).contains("ios")
    }

    @Test fun `the platform is android or ios, in any case`() {
        assertThat(run(plan(platform = "android")).platform).isEqualTo(DevicePlatform.Android)
        assertThat(run(plan(platform = "iOS")).platform).isEqualTo(DevicePlatform.Ios)
    }

    @Test fun `the flow file is the absolute path of the flow, and its text is read from the file`() {
        val flow = flow()
        val flowFile = run(plan(flow = flow)).flowFile
        assertThat(flowFile.path).isEqualTo(flow)
        assertThat(flowFile.text).isNull()
    }

    @Test fun `the workspace root is the nearest parent folder that holds config yaml`() {
        dir.resolve("config.yaml").writeText("flows:\n  - '**'\n")
        dir.resolve("workspace/config.yaml").also { it.parent.createDirectories() }.writeText("flows:\n  - '**'\n")
        val flow = flow("workspace/login/deep/flow.yaml")
        assertThat(run(plan(flow = flow)).flowFile.workspaceRoot).isEqualTo(dir.resolve("workspace"))
    }

    @Test fun `the workspace root is the flow's own folder when that folder holds config yaml`() {
        dir.resolve("config.yaml").writeText("flows:\n  - '**'\n")
        dir.resolve("workspace/config.yaml").also { it.parent.createDirectories() }.writeText("flows:\n  - '**'\n")
        val flow = flow("workspace/flow.yaml")
        assertThat(run(plan(flow = flow)).flowFile.workspaceRoot).isEqualTo(dir.resolve("workspace"))
    }

    @Test fun `the workspace root is the flow's own folder when no parent folder holds config yaml`() {
        val flow = flow("workspace/login/flow.yaml")
        assertThat(run(plan(flow = flow)).flowFile.workspaceRoot).isEqualTo(dir.resolve("workspace/login"))
    }

    @Test fun `the walk for the workspace root stops at the folder that holds a git folder`() {
        dir.resolve("config.yaml").writeText("flows:\n  - '**'\n")
        dir.resolve("repo/.git").createDirectories()
        val flow = flow("repo/flows/flow.yaml")
        assertThat(run(plan(flow = flow)).flowFile.workspaceRoot).isEqualTo(dir.resolve("repo/flows"))
    }

    @Test fun `the walk for the workspace root stops at the folder that holds a git file, as a worktree has`() {
        dir.resolve("config.yaml").writeText("flows:\n  - '**'\n")
        dir.resolve("repo").createDirectories().resolve(".git").writeText("gitdir: elsewhere\n")
        val flow = flow("repo/flows/flow.yaml")
        assertThat(run(plan(flow = flow)).flowFile.workspaceRoot).isEqualTo(dir.resolve("repo/flows"))
    }

    @Test fun `the folder that holds a git folder is the workspace root when it holds config yaml`() {
        dir.resolve("config.yaml").writeText("flows:\n  - '**'\n")
        dir.resolve("repo/.git").createDirectories()
        dir.resolve("repo/config.yaml").writeText("flows:\n  - '**'\n")
        val flow = flow("repo/flows/flow.yaml")
        assertThat(run(plan(flow = flow)).flowFile.workspaceRoot).isEqualTo(dir.resolve("repo"))
    }

    @Test fun `the home directory is not the workspace root, though it holds config yaml`() {
        val home = dir.resolve("home").createDirectories()
        home.resolve("config.yaml").writeText("theme: dark\n")
        val flow = flow("home/projects/app/flow.yaml")
        assertThat(run(plan(flow = flow, home = home)).flowFile.workspaceRoot).isEqualTo(home.resolve("projects/app"))
    }

    @Test fun `a folder above the home directory is not the workspace root, though it holds config yaml`() {
        val home = dir.resolve("home").createDirectories()
        dir.resolve("config.yaml").writeText("theme: dark\n")
        val flow = flow("home/projects/app/flow.yaml")
        assertThat(run(plan(flow = flow, home = home)).flowFile.workspaceRoot).isEqualTo(home.resolve("projects/app"))
    }

    @Test fun `a folder above the home directory is not the workspace root for a flow outside the home directory`() {
        val home = dir.resolve("users/ada").createDirectories()
        dir.resolve("config.yaml").writeText("theme: dark\n")
        val flow = flow("scratch/app/flow.yaml")
        assertThat(run(plan(flow = flow, home = home)).flowFile.workspaceRoot).isEqualTo(dir.resolve("scratch/app"))
    }

    @Test fun `a folder below the home directory that holds config yaml is the workspace root`() {
        val home = dir.resolve("home").createDirectories()
        home.resolve("projects/config.yaml").also { it.parent.createDirectories() }.writeText("flows:\n  - '**'\n")
        val flow = flow("home/projects/app/flow.yaml")
        assertThat(run(plan(flow = flow, home = home)).flowFile.workspaceRoot).isEqualTo(home.resolve("projects"))
    }

    @Test fun `the output directory is maestro3 and the flow's name under the output root`() {
        val flow = flow("workspace/login.yaml")
        assertThat(run(plan(flow = flow)).options.outputDir).isEqualTo(outputRoot.resolve("maestro3/login"))
    }

    @Test fun `planning creates nothing`() {
        run(plan())
        assertThat(outputRoot.toFile().exists()).isFalse()
    }

    @Test fun `an output directory that exists and is empty is used`() {
        val outputDir = outputRoot.resolve("maestro3/flow").createDirectories()
        assertThat(run(plan()).options.outputDir).isEqualTo(outputDir)
    }

    @Test fun `an output directory that exists and is not empty is refused`() {
        val outputDir = outputRoot.resolve("maestro3/flow").createDirectories()
        outputDir.resolve("manifest.json").writeText("{}")
        val message = refusal(plan())
        assertThat(message).contains(outputDir.toString())
        assertThat(message).contains("not empty")
    }

    @Test fun `env is what -e gave when no device was named`() {
        val env = mapOf("USERNAME" to "ada", "PASSWORD" to "s3cret")
        val run = run(plan(env = env, udid = null))
        assertThat(run.options.env).isEqualTo(env)
        assertThat(run.udid).isNull()
    }

    @Test fun `env is what -e gave, plus MAESTRO_DEVICE_UDID when a device was named`() {
        val run = run(plan(env = mapOf("USERNAME" to "ada", "MAESTRO_DEVICE_UDID" to "from -e"), udid = "emulator-5554"))
        assertThat(run.options.env).isEqualTo(mapOf("USERNAME" to "ada", "MAESTRO_DEVICE_UDID" to "emulator-5554"))
        assertThat(run.udid).isEqualTo("emulator-5554")
    }

    @Test fun `only the env and the output directory are set in the options`() {
        val options = run(plan()).options
        assertThat(options.copy(env = emptyMap())).isEqualTo(
            maestro.flowexecutor.contract.FlowOptions(env = emptyMap(), outputDir = options.outputDir),
        )
    }

    // The step lines and the result lines.

    private val startedAt: Instant = Instant.parse("2027-01-01T00:00:00Z")
    private val notFound = ExpectationFailed("element_not_found", "No element matched text \"Log in\"")

    private val notBuilt = FlowInvalid(
        "command_unsupported",
        "This command is not built for this platform yet",
        detail = "Keyboard.hide is not built for IOS_SIM",
    )

    private fun started(stepId: Int, parentStepId: Int?, description: String) =
        StepStarted("flow.yaml", stepId, parentStepId, "command-$stepId", "tapOn", description, dir.resolve("flow.yaml"), stepId + 3, startedAt)

    private fun finished(stepId: Int, outcome: StepOutcome) =
        StepFinished("flow.yaml", stepId, outcome, (outcome as? StepOutcome.Failed)?.failure, emptyList(), startedAt)

    @Test fun `a finished step prints one line, indented by how deep it is, and a started step prints nothing`() = runBlocking {
        val out = StringBuilder()
        val listener = stepLines(out)
        listener.onStepStarted(started(0, null, "launchApp com.example.app"))
        listener.onStepFinished(finished(0, StepOutcome.Passed))
        listener.onStepStarted(started(1, null, "runFlow (inline)"))
        listener.onStepStarted(started(2, 1, "repeat 2 times"))
        listener.onStepStarted(started(3, 2, "tap on \"Log in\""))
        assertThat(out.lines().filter { it.isNotEmpty() }).containsExactly("passed   launchApp com.example.app")
        listener.onStepFinished(finished(3, StepOutcome.Failed(notFound)))
        listener.onStepFinished(finished(2, StepOutcome.Skipped("the condition was not met")))
        listener.onStepFinished(finished(1, StepOutcome.Warned(notFound)))
        assertThat(out.lines().filter { it.isNotEmpty() }).containsExactly(
            "passed   launchApp com.example.app",
            "failed       tap on \"Log in\": element_not_found: No element matched text \"Log in\"",
            "skipped    repeat 2 times: the condition was not met",
            "warned   runFlow (inline): element_not_found: No element matched text \"Log in\"",
        ).inOrder()
    }

    @Test fun `a failed step prints no detail under its line, and a warned step prints its detail one level deeper than the step`() = runBlocking {
        val out = StringBuilder()
        val listener = stepLines(out)
        listener.onStepStarted(started(0, null, "runFlow (inline)"))
        listener.onStepStarted(started(1, 0, "hideKeyboard"))
        listener.onStepStarted(started(2, 0, "tap on \"Log in\""))
        listener.onStepFinished(finished(1, StepOutcome.Failed(notBuilt)))
        listener.onStepFinished(finished(2, StepOutcome.Failed(notFound)))
        listener.onStepFinished(finished(0, StepOutcome.Warned(notBuilt)))
        assertThat(out.lines().filter { it.isNotEmpty() }).containsExactly(
            "failed     hideKeyboard: command_unsupported: This command is not built for this platform yet",
            "failed     tap on \"Log in\": element_not_found: No element matched text \"Log in\"",
            "warned   runFlow (inline): command_unsupported: This command is not built for this platform yet",
            "           Keyboard.hide is not built for IOS_SIM",
        ).inOrder()
    }

    @Test fun `a warned step's detail of several lines is printed line by line, and a blank detail is not printed`() = runBlocking {
        val out = StringBuilder()
        val listener = stepLines(out)
        listener.onStepStarted(started(0, null, "hideKeyboard"))
        listener.onStepFinished(finished(0, StepOutcome.Warned(notBuilt.copy(detail = "Keyboard.hide is not built\n\n  for IOS_SIM\n"))))
        listener.onStepStarted(started(1, null, "hideKeyboard"))
        listener.onStepFinished(finished(1, StepOutcome.Warned(notBuilt.copy(detail = " \n"))))
        assertThat(out.lines().filter { it.isNotEmpty() }).containsExactly(
            "warned   hideKeyboard: command_unsupported: This command is not built for this platform yet",
            "           Keyboard.hide is not built",
            "             for IOS_SIM",
            "warned   hideKeyboard: command_unsupported: This command is not built for this platform yet",
        ).inOrder()
    }

    /** A detail of [count] lines, as a crash report is: `frame 1` to `frame <count>`, with a blank line in it. */
    private fun frames(count: Int): String = (1..count).joinToString("\n") { if (it == 2) "\nframe $it" else "frame $it" }

    @Test fun `a warned step's detail of more than 40 lines prints 40 of them, then how many were left out`() = runBlocking {
        val out = StringBuilder()
        val listener = stepLines(out)
        listener.onStepStarted(started(0, null, "hideKeyboard"))
        listener.onStepFinished(finished(0, StepOutcome.Warned(notBuilt.copy(detail = frames(40)))))
        listener.onStepStarted(started(1, null, "hideKeyboard"))
        listener.onStepFinished(finished(1, StepOutcome.Warned(notBuilt.copy(detail = frames(41)))))
        listener.onStepStarted(started(2, null, "hideKeyboard"))
        listener.onStepFinished(finished(2, StepOutcome.Warned(notBuilt.copy(detail = frames(123)))))
        val warned = "warned   hideKeyboard: command_unsupported: This command is not built for this platform yet"
        val fortyFrames = (1..40).map { "           frame $it" }
        assertThat(out.lines().filter { it.isNotEmpty() }).containsExactlyElementsIn(
            listOf(warned) + fortyFrames +
                listOf(warned) + fortyFrames + "           (1 more line of detail is not shown)" +
                listOf(warned) + fortyFrames + "           (83 more lines of detail are not shown)",
        ).inOrder()
    }

    @Test fun `a passed result prints the verdict and the output directory`() {
        val lines = resultLines(FlowExecutionResult(Verdict.Passed, null, ArtifactManifest()), outputRoot)
        assertThat(lines).containsExactly("Passed", "Output: $outputRoot").inOrder()
    }

    @Test fun `a result that did not pass prints the verdict, the failure's code and message, and the output directory`() {
        val lines = resultLines(FlowExecutionResult(Verdict.Failed, notFound, ArtifactManifest()), outputRoot)
        assertThat(lines).containsExactly(
            "Failed",
            "element_not_found: No element matched text \"Log in\"",
            "Output: $outputRoot",
        ).inOrder()
    }

    @Test fun `a result whose failure has a detail prints the detail after the failure's line`() {
        val lines = resultLines(FlowExecutionResult(Verdict.Failed, notBuilt, ArtifactManifest()), outputRoot)
        assertThat(lines).containsExactly(
            "Failed",
            "command_unsupported: This command is not built for this platform yet",
            "  Keyboard.hide is not built for IOS_SIM",
            "Output: $outputRoot",
        ).inOrder()
    }

    @Test fun `a result's detail of several lines is printed line by line, and a blank detail is not printed`() {
        val severalLines = notBuilt.copy(detail = "Keyboard.hide is not built\n\n  for IOS_SIM\n")
        assertThat(resultLines(FlowExecutionResult(Verdict.Failed, severalLines, ArtifactManifest()), outputRoot)).containsExactly(
            "Failed",
            "command_unsupported: This command is not built for this platform yet",
            "  Keyboard.hide is not built",
            "    for IOS_SIM",
            "Output: $outputRoot",
        ).inOrder()
        assertThat(resultLines(FlowExecutionResult(Verdict.Failed, notBuilt.copy(detail = ""), ArtifactManifest()), outputRoot)).containsExactly(
            "Failed",
            "command_unsupported: This command is not built for this platform yet",
            "Output: $outputRoot",
        ).inOrder()
    }

    private val crashed = AppCrashed("app_crashed", "com.example.app crashed")

    @Test fun `a result's detail of more than 40 lines prints 40 of them, then how many were left out`() {
        fun lines(detail: String) =
            resultLines(FlowExecutionResult(Verdict.Failed, crashed.copy(detail = detail), ArtifactManifest()), outputRoot)
        val fortyFrames = (1..40).map { "  frame $it" }
        assertThat(lines(frames(40))).containsExactlyElementsIn(
            listOf("Failed", "app_crashed: com.example.app crashed") + fortyFrames + "Output: $outputRoot",
        ).inOrder()
        assertThat(lines(frames(41))).containsExactlyElementsIn(
            listOf("Failed", "app_crashed: com.example.app crashed") + fortyFrames +
                "  (1 more line of detail is not shown)" + "Output: $outputRoot",
        ).inOrder()
        assertThat(lines(frames(1_200))).containsExactlyElementsIn(
            listOf("Failed", "app_crashed: com.example.app crashed") + fortyFrames +
                "  (1160 more lines of detail are not shown)" + "Output: $outputRoot",
        ).inOrder()
    }

    // The option on `maestro test`. Neither case reaches a device.

    private data class Ran(val code: Int, val out: String, val err: String)

    private fun maestroTest(vararg args: String): Ran {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val previousOut = System.out
        val previousErr = System.err
        System.setOut(PrintStream(out, true))
        System.setErr(PrintStream(err, true))
        try {
            val code = CommandLine(TestCommand()).execute(*args, "--test-output-dir", outputRoot.toString())
            return Ran(code, out.toString(), err.toString())
        } finally {
            System.setOut(previousOut)
            System.setErr(previousErr)
        }
    }

    @Test fun `maestro test with the option and a directory prints the refusal and exits 1`() {
        flow("workspace/flow.yaml")
        val ran = maestroTest("--maestro-3", "-p", "android", dir.resolve("workspace").toString())
        assertThat(ran.err).contains("--maestro-3 runs one flow file")
        assertThat(ran.code).isEqualTo(1)
        assertThat(outputRoot.toFile().exists()).isFalse()
    }

    @Test fun `maestro test with the option and two flow files prints the refusal and exits 1`() {
        val ran = maestroTest("--maestro-3", "-p", "android", flow("a.yaml").toString(), flow("b.yaml").toString())
        assertThat(ran.err).contains("--maestro-3 runs one flow file")
        assertThat(ran.code).isEqualTo(1)
        assertThat(outputRoot.toFile().exists()).isFalse()
    }

    @Test fun `the option is not in the help of maestro test`() {
        val usage = CommandLine(TestCommand()).usageMessage
        assertThat(usage).contains("--test-output-dir")
        assertThat(usage).doesNotContain("--maestro-3")
    }
}
