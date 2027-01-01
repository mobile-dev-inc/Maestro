package maestro.cli.runner

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import maestro.cli.runner.FlowEventFixtures.assertionFailed
import maestro.cli.runner.FlowEventFixtures.flowFinished
import maestro.cli.runner.FlowEventFixtures.flowStarted
import maestro.cli.runner.FlowEventFixtures.scriptFailed
import maestro.cli.runner.FlowEventFixtures.stepFinished
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import maestro.flowrunner.FlowResult
import maestro.flowrunner.FlowSuite
import maestro.flowrunner.FlowSuiteResult
import maestro.flowrunner.SuiteFinished
import maestro.flowrunner.SuiteStarted
import org.jline.jansi.Ansi
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Paths
import kotlin.time.Duration.Companion.seconds

class SuiteViewListenerTest {

    private val printed = ByteArrayOutputStream()
    private lateinit var originalOut: PrintStream
    private var ansiWasEnabled = true

    private val root = Paths.get("/workspace")
    private val login = FlowFile(root.resolve("login.yaml"), root)
    private val checkout = FlowFile(root.resolve("checkout.yaml"), root)
    private val settings = FlowFile(root.resolve("settings.yaml"), root)

    @BeforeEach
    fun setUp() {
        originalOut = System.out
        System.setOut(PrintStream(printed))
        ansiWasEnabled = Ansi.isEnabled()
        Ansi.setEnabled(false)
    }

    @AfterEach
    fun tearDown() {
        System.setOut(originalOut)
        Ansi.setEnabled(ansiWasEnabled)
    }

    private fun lines() = printed.toString().lines().filter { it.isNotBlank() }

    private fun executed(flowFile: FlowFile, verdict: Verdict = Verdict.Passed) =
        FlowResult.Executed(flowFile, flowFile.id.removeSuffix(".yaml"), verdict, failure = null, duration = 1.seconds)

    @Test
    fun `prints a line for each flow as it ends and the count at the end`() = runBlocking {
        // Given
        val suite = FlowSuite(otherFlows = listOf(login, checkout))
        val listener = SuiteViewListener(suite)
        val failure = assertionFailed("Assertion is false: \"Pay\" is visible")

        // When
        listener.onSuiteStarted(SuiteStarted(suite.flows))
        listener.onFlowStarted(flowStarted(login.id, name = "Log in"))
        listener.onFlowFinished(flowFinished(flowId = login.id, at = 2_000))
        listener.onFlowStarted(flowStarted(checkout.id, name = "checkout", at = 2_000))
        listener.onStepFinished(stepFinished(0, StepOutcome.Failed(failure), flowId = checkout.id))
        listener.onFlowFinished(flowFinished(failure, flowId = checkout.id, at = 2_890))
        listener.onSuiteFinished(SuiteFinished(FlowSuiteResult(listOf(executed(login), executed(checkout, Verdict.Failed)))))

        // Then
        assertThat(lines()).containsExactly(
            "Waiting for flows to complete...",
            "[Passed] Log in (2s)",
            "[Failed] checkout (890ms) (Assertion is false: \"Pay\" is visible)",
            "1/2 Flow Failed",
        ).inOrder()
    }

    @Test
    fun `says how long the suite took when every flow passed`() = runBlocking {
        // Given
        val suite = FlowSuite(otherFlows = listOf(login))
        val listener = SuiteViewListener(suite)

        // When
        listener.onSuiteStarted(SuiteStarted(suite.flows))
        listener.onFlowStarted(flowStarted(login.id, name = "login"))
        listener.onFlowFinished(flowFinished(flowId = login.id, at = 1_000))
        listener.onSuiteFinished(SuiteFinished(FlowSuiteResult(listOf(executed(login)))))

        // Then
        assertThat(lines().last()).matches("1/1 Flow Passed in \\d+(ms|s)")
    }

    @Test
    fun `shows no message beside a flow that did not end at a failed command`() = runBlocking {
        // Given
        val suite = FlowSuite(otherFlows = listOf(login, checkout, settings))
        val listener = SuiteViewListener(suite)
        val assertion = assertionFailed("Assertion is false: \"Pay\" is visible")
        val crash = AppCrashed(FailureCodes.APP_CRASHED, "The app crashed", stepFailure = assertion)
        val script = scriptFailed()

        // When: a crash, which the failed command does not explain
        listener.onSuiteStarted(SuiteStarted(suite.flows))
        listener.onFlowStarted(flowStarted(login.id, name = "login"))
        listener.onStepFinished(stepFinished(0, StepOutcome.Failed(assertion), flowId = login.id))
        listener.onFlowFinished(flowFinished(crash, flowId = login.id))

        // When: a script that threw
        listener.onFlowStarted(flowStarted(checkout.id, name = "checkout"))
        listener.onStepFinished(stepFinished(0, StepOutcome.Failed(script), flowId = checkout.id))
        listener.onFlowFinished(flowFinished(script, flowId = checkout.id))

        // When: a flow that does not load, which sends no FlowStarted
        listener.onFlowFinished(flowFinished(FlowInvalid(FailureCodes.FLOW_INVALID, "The flow does not load"), flowId = settings.id))

        // Then
        assertThat(lines().drop(1)).containsExactly(
            "[Failed] login (0s)",
            "[Failed] checkout (0s)",
            "[Failed] settings (0s)",
        ).inOrder()
    }

    @Test
    fun `says that the ordered flows stop when one fails and the suite does not continue on failure`() = runBlocking {
        // Given
        val suite = FlowSuite(orderedFlows = listOf(login, checkout), orderedFlowsContinueOnFailure = false, otherFlows = listOf(settings))
        val listener = SuiteViewListener(suite)
        val failure = assertionFailed()

        // When
        listener.onSuiteStarted(SuiteStarted(suite.flows))
        listener.onFlowStarted(flowStarted(login.id, name = "login"))
        listener.onFlowFinished(flowFinished(failure, flowId = login.id))
        listener.onFlowStarted(flowStarted(settings.id, name = "settings"))
        listener.onFlowFinished(flowFinished(flowId = settings.id))
        listener.onSuiteFinished(
            SuiteFinished(FlowSuiteResult(listOf(executed(login, Verdict.Failed), FlowResult.NotRun(checkout), executed(settings)))),
        )

        // Then: the flow that was not run is neither listed nor counted
        assertThat(lines().drop(1)).containsExactly(
            "[Failed] login (0s)",
            "Flow login failed and continueOnFailure is set to false, aborting running sequential Flows",
            "[Passed] settings (0s)",
            "1/2 Flow Failed",
        ).inOrder()
    }

    @Test
    fun `says nothing about the ordered flows when the suite continues on failure, or when the flow is not ordered`() = runBlocking {
        // Given
        val suite = FlowSuite(orderedFlows = listOf(login), orderedFlowsContinueOnFailure = true, otherFlows = listOf(settings))
        val listener = SuiteViewListener(suite)

        // When
        listener.onSuiteStarted(SuiteStarted(suite.flows))
        listOf(login, settings).forEach {
            listener.onFlowStarted(flowStarted(it.id, name = it.id))
            listener.onFlowFinished(flowFinished(assertionFailed(), flowId = it.id))
        }

        // Then
        assertThat(printed.toString()).doesNotContain("aborting")
    }

    @Test
    fun `lists a flow whose executor threw, which sent no event for its end`() = runBlocking {
        // Given
        val suite = FlowSuite(otherFlows = listOf(login, checkout))
        val listener = SuiteViewListener(suite)
        val threw = FlowResult.Executed(
            flowFile = checkout,
            name = "checkout",
            verdict = Verdict.Errored,
            failure = InternalError(FailureCodes.INTERNAL_ERROR, "The executor threw"),
            duration = 3.seconds,
        )

        // When
        listener.onSuiteStarted(SuiteStarted(suite.flows))
        listener.onFlowStarted(flowStarted(login.id, name = "login"))
        listener.onFlowFinished(flowFinished(flowId = login.id))
        listener.onSuiteFinished(SuiteFinished(FlowSuiteResult(listOf(executed(login), threw))))

        // Then
        assertThat(lines().drop(1)).containsExactly(
            "[Passed] login (0s)",
            "[Failed] checkout (3s)",
            "1/2 Flow Failed",
        ).inOrder()
    }
}
