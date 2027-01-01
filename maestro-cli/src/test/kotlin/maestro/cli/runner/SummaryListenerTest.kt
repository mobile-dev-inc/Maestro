package maestro.cli.runner

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import maestro.cli.model.FlowStatus
import maestro.cli.model.TestExecutionSummary
import maestro.cli.runner.FlowEventFixtures.T0
import maestro.cli.runner.FlowEventFixtures.assertionFailed
import maestro.cli.runner.FlowEventFixtures.flow
import maestro.cli.runner.FlowEventFixtures.flowFinished
import maestro.cli.runner.FlowEventFixtures.flowStarted
import maestro.cli.runner.FlowEventFixtures.scriptFailed
import maestro.cli.runner.FlowEventFixtures.stepFinished
import maestro.cli.runner.FlowEventFixtures.stepStarted
import maestro.cli.util.WorkingDirectory
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import maestro.flowrunner.FlowResult
import maestro.flowrunner.FlowSuiteResult
import maestro.flowrunner.SuiteFinished
import maestro.flowrunner.SuiteStarted
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Paths
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SummaryListenerTest {

    private val root = Paths.get("/workspace")
    private val login = FlowFile(root.resolve("flows/login.yaml"), root)
    private val checkout = FlowFile(root.resolve("checkout.yaml"), root)
    private lateinit var originalBaseDir: File

    @BeforeEach
    fun setUp() {
        originalBaseDir = WorkingDirectory.baseDir
        WorkingDirectory.baseDir = root.toFile()
    }

    @AfterEach
    fun tearDown() {
        WorkingDirectory.baseDir = originalBaseDir
    }

    // The wall clock the listener reads: at the start of the run, and when it ends.
    private val clock = ArrayDeque(listOf(50_000L, 52_500L))

    private fun listener(captureSteps: Boolean = false, flows: Map<FlowFile, FlowInfo> = emptyMap()) = SummaryListener(
        deviceName = "Pixel 9",
        captureSteps = captureSteps,
        flowInfo = { flows[it] },
        now = { if (clock.size > 1) clock.removeFirst() else clock.first() },
    )

    private fun executed(flowFile: FlowFile, verdict: Verdict = Verdict.Passed) =
        FlowResult.Executed(flowFile, flowFile.path.fileName.toString(), verdict, failure = null, duration = 1.seconds)

    /** Runs one flow that ends with [failure] after the steps in [steps], and gives its entry in the summary. */
    private fun resultOf(
        failure: maestro.flowexecutor.contract.Failure?,
        verdict: Verdict? = null,
        steps: suspend (SummaryListener) -> Unit = {},
    ): TestExecutionSummary.FlowResult = runBlocking {
        val listener = listener()
        listener.onSuiteStarted(SuiteStarted(listOf(login)))
        listener.onFlowStarted(flowStarted(login.id, name = "login"))
        steps(listener)
        listener.onFlowFinished(flowFinished(failure, verdict, flowId = login.id))
        listener.onSuiteFinished(SuiteFinished(FlowSuiteResult(listOf(executed(login)))))
        listener.summary!!.suites.single().flows.single()
    }

    @Test
    fun `has no summary until the run has ended`() = runBlocking {
        // Given
        val listener = listener()

        // When
        listener.onSuiteStarted(SuiteStarted(listOf(login)))

        // Then
        assertThat(listener.summary).isNull()
    }

    @Test
    fun `summarises each flow with what the reports say about it`() = runBlocking {
        // Given
        val listener = listener(flows = mapOf(login to flow(name = "Log in", properties = mapOf("owner" to "someone"))))
        val failure = assertionFailed("Assertion is false: \"Pay\" is visible")

        // When
        listener.onSuiteStarted(SuiteStarted(listOf(login, checkout)))
        listener.onFlowStarted(flowStarted(login.id, name = "Log in", tags = listOf("smoke"), at = 100))
        listener.onFlowFinished(flowFinished(flowId = login.id, at = 2_100))
        listener.onFlowStarted(flowStarted(checkout.id, name = "checkout", at = 2_200))
        listener.onStepFinished(stepFinished(0, StepOutcome.Failed(failure), flowId = checkout.id))
        listener.onFlowFinished(flowFinished(failure, flowId = checkout.id, at = 2_500))
        listener.onSuiteFinished(SuiteFinished(FlowSuiteResult(listOf(executed(login), executed(checkout, Verdict.Failed)))))

        // Then
        val summary = listener.summary!!
        assertThat(summary.passed).isFalse()
        assertThat(summary.passedCount).isEqualTo(1)
        assertThat(summary.totalTests).isEqualTo(2)
        val suite = summary.suites.single()
        assertThat(suite.passed).isFalse()
        assertThat(suite.deviceName).isEqualTo("Pixel 9")
        assertThat(suite.duration).isEqualTo(2_500.milliseconds)
        assertThat(suite.startTime).isEqualTo(50_000L)
        assertThat(suite.flows).containsExactly(
            TestExecutionSummary.FlowResult(
                name = "Log in",
                fileName = "login",
                filePath = "flows/login.yaml",
                status = FlowStatus.SUCCESS,
                failure = null,
                duration = 2.seconds,
                startTime = T0.toEpochMilli() + 100,
                properties = mapOf("owner" to "someone"),
                tags = listOf("smoke"),
            ),
            TestExecutionSummary.FlowResult(
                name = "checkout",
                fileName = "checkout",
                filePath = "checkout.yaml",
                status = FlowStatus.ERROR,
                failure = TestExecutionSummary.Failure("Assertion is false: \"Pay\" is visible"),
                duration = 300.milliseconds,
                startTime = T0.toEpochMilli() + 2_200,
                properties = null,
                tags = emptyList(),
            ),
        ).inOrder()
    }

    @Test
    fun `a flow that ended at a failed command reports that command's message`() {
        val failure = assertionFailed("Element not found: Pay")

        val result = resultOf(failure) { it.onStepFinished(stepFinished(0, StepOutcome.Failed(failure), flowId = login.id)) }

        assertThat(result.failure).isEqualTo(TestExecutionSummary.Failure("Element not found: Pay"))
    }

    @Test
    fun `a flow whose command failed on a script error reports an unknown error`() {
        val failure = scriptFailed()

        val result = resultOf(failure) { it.onStepFinished(stepFinished(0, StepOutcome.Failed(failure), flowId = login.id)) }

        assertThat(result.failure).isEqualTo(TestExecutionSummary.Failure("Unknown error"))
    }

    @Test
    fun `a flow that failed before any command reports what failed`() {
        val result = resultOf(scriptFailed("TypeError: Cannot read property 'foo' of undefined"))

        assertThat(result.failure).isEqualTo(TestExecutionSummary.Failure("TypeError: Cannot read property 'foo' of undefined"))
    }

    @Test
    fun `a flow whose app crashed reports the crash and not the command that failed because of it`() {
        val assertion = assertionFailed()
        val crash = AppCrashed(FailureCodes.APP_CRASHED, "com.example crashed: NullPointerException", stepFailure = assertion)

        val result = resultOf(crash) { it.onStepFinished(stepFinished(0, StepOutcome.Failed(assertion), flowId = login.id)) }

        assertThat(result.failure).isEqualTo(TestExecutionSummary.Failure("com.example crashed: NullPointerException"))
    }

    @Test
    fun `a flow whose device went away reports that, and is an error`() {
        val gone = DeviceUnavailable(FailureCodes.DEVICE_UNAVAILABLE, "The device went away")

        val result = resultOf(gone, Verdict.Errored) { it.onStepFinished(stepFinished(0, StepOutcome.Failed(gone), flowId = login.id)) }

        assertThat(result.status).isEqualTo(FlowStatus.ERROR)
        assertThat(result.failure).isEqualTo(TestExecutionSummary.Failure("The device went away"))
    }

    @Test
    fun `a flow that does not load reports why, under its file's name`() = runBlocking {
        // Given
        val listener = listener()

        // When: a flow that does not load sends no FlowStarted
        listener.onSuiteStarted(SuiteStarted(listOf(login)))
        listener.onFlowFinished(flowFinished(FlowInvalid(FailureCodes.FLOW_INVALID, "The flow does not load"), flowId = login.id))
        listener.onSuiteFinished(SuiteFinished(FlowSuiteResult(listOf(executed(login, Verdict.Failed)))))

        // Then
        val result = listener.summary!!.suites.single().flows.single()
        assertThat(result.name).isEqualTo("login")
        assertThat(result.status).isEqualTo(FlowStatus.ERROR)
        assertThat(result.failure).isEqualTo(TestExecutionSummary.Failure("The flow does not load"))
    }

    @Test
    fun `lists each command once, in the order they last started, when steps are asked for`() = runBlocking {
        // Given
        val listener = listener(captureSteps = true)
        val failure = assertionFailed()

        // When: a repeat of two passes, whose second pass fails
        listener.onSuiteStarted(SuiteStarted(listOf(login)))
        listener.onFlowStarted(flowStarted(login.id, name = "login"))
        listener.onStepStarted(stepStarted(0, "/commands/0", "Launch app", flowId = login.id, at = 0))
        listener.onStepFinished(stepFinished(0, flowId = login.id, at = 1_500))
        listener.onStepStarted(stepStarted(1, "/commands/1", "Repeat 2 times", flowId = login.id, at = 1_500))
        listener.onStepStarted(stepStarted(2, "/commands/1/subcommands/0", "Tap on Next", parent = 1, flowId = login.id, at = 1_500))
        listener.onStepFinished(stepFinished(2, flowId = login.id, at = 1_600))
        listener.onStepStarted(stepStarted(3, "/commands/1/subcommands/0", "Tap on Next", parent = 1, flowId = login.id, at = 1_600))
        listener.onStepFinished(stepFinished(3, StepOutcome.Failed(failure), flowId = login.id, at = 1_642))
        listener.onStepFinished(stepFinished(1, StepOutcome.Failed(failure), flowId = login.id, at = 1_650))
        listener.onFlowFinished(flowFinished(failure, flowId = login.id, at = 1_700))
        listener.onSuiteFinished(SuiteFinished(FlowSuiteResult(listOf(executed(login, Verdict.Failed)))))

        // Then
        assertThat(listener.summary!!.suites.single().flows.single().steps).containsExactly(
            TestExecutionSummary.StepResult("1. Launch app", "COMPLETED", "1.5s"),
            TestExecutionSummary.StepResult("2. Repeat 2 times", "FAILED", "150ms"),
            TestExecutionSummary.StepResult("3. Tap on Next", "FAILED", "42ms"),
        ).inOrder()
    }

    @Test
    fun `lists no steps when they are not asked for`() = runBlocking {
        // Given
        val listener = listener(captureSteps = false)

        // When
        listener.onSuiteStarted(SuiteStarted(listOf(login)))
        listener.onFlowStarted(flowStarted(login.id, name = "login"))
        listener.onStepStarted(stepStarted(0, "/commands/0", "Launch app", flowId = login.id))
        listener.onStepFinished(stepFinished(0, flowId = login.id))
        listener.onFlowFinished(flowFinished(flowId = login.id))
        listener.onSuiteFinished(SuiteFinished(FlowSuiteResult(listOf(executed(login)))))

        // Then
        assertThat(listener.summary!!.suites.single().flows.single().steps).isEmpty()
    }

    @Test
    fun `leaves out a flow that was not run, and includes one whose executor threw`() = runBlocking {
        // Given
        val listener = listener()
        val threw = FlowResult.Executed(
            flowFile = checkout,
            name = "checkout",
            verdict = Verdict.Errored,
            failure = InternalError(FailureCodes.INTERNAL_ERROR, "The executor threw"),
            duration = 3.seconds,
        )

        // When
        listener.onSuiteStarted(SuiteStarted(listOf(login, checkout)))
        listener.onSuiteFinished(SuiteFinished(FlowSuiteResult(listOf(FlowResult.NotRun(login), threw))))

        // Then
        val flows = listener.summary!!.suites.single().flows
        assertThat(flows.map { it.name }).containsExactly("checkout")
        assertThat(flows.single().status).isEqualTo(FlowStatus.ERROR)
        assertThat(flows.single().failure).isEqualTo(TestExecutionSummary.Failure("The executor threw"))
        assertThat(listener.summary!!.passed).isFalse()
    }
}
