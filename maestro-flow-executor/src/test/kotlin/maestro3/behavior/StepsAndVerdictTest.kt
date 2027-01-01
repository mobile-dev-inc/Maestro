package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import dev.mobile.devicecore.prototype.api.Match
import dev.mobile.devicecore.prototype.api.Selector
import dev.mobile.devicecore.prototype.api.TextSource
import dev.mobile.devicecore.prototype.api.still
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FailureCodes.DEVICE_UNAVAILABLE
import maestro.flowexecutor.contract.FailureCodes.INTERNAL_ERROR
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.Ended.Failed
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.commands.AssertVisibleStep
import maestro.flowexecutor.maestro3.commands.DeviceStep
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import maestro.flowexecutor.maestro3.interpreter.Clock
import org.junit.jupiter.api.Test
import java.time.Instant

/** What a flat list of commands with literal values gives: the steps, the events and the verdict. */
class StepsAndVerdictTest {

    @Test
    fun `a flow of passing steps passes`() {
        val flow = """
            appId: com.example
            ---
            - launchApp
            - tapOn: Continue
        """

        val execution = execute(flow, FakeDevice())

        assertThat(execution.steps).containsExactly(
            StepSummary("launchApp com.example", Passed),
            StepSummary("""tapOn "Continue"""", Passed),
        ).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(execution.failure).isNull()
    }

    @Test
    fun `a failed step fails the flow and stops the commands after it`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn: B
            - tapOn: C
        """
        val device = FakeDevice(
            TapOnStep(element(text = "B")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "A"""", Passed),
            StepSummary("""tapOn "B"""", Failed, ELEMENT_NOT_FOUND),
        ).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(execution.failure?.code).isEqualTo(ELEMENT_NOT_FOUND)
        assertThat(device.steps).containsExactly(
            TapOnStep(element(text = "A")),
            TapOnStep(element(text = "B")),
        ).inOrder()
    }

    @Test
    fun `FlowStarted is the first event and FlowFinished the last`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """

        val execution = execute(flow, FakeDevice())

        val first = execution.events.firstOrNull()
        assertThat(first).isInstanceOf(FlowStarted::class.java)
        first as FlowStarted
        assertThat(first.name).isEqualTo("flow")
        assertThat(first.appId).isEqualTo("com.example")
        assertThat(execution.events.last()).isInstanceOf(FlowFinished::class.java)
    }

    @Test
    fun `FlowStarted carries the flow's name and tags`() {
        val flow = """
            appId: com.example
            name: Log in
            tags:
              - smoke
              - login
            ---
            - tapOn: A
        """

        val execution = execute(flow, FakeDevice())

        assertThat(execution.events.filterIsInstance<FlowStarted>().map { it.name }).containsExactly("Log in")
        assertThat(execution.events.filterIsInstance<FlowStarted>().map { it.tags })
            .isEqualTo(listOf(listOf("smoke", "login")))
    }

    @Test
    fun `every event carries the flow id`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """

        val execution = execute(flow, FakeDevice())

        assertThat(execution.events.map { it::class }).containsAtLeast(
            FlowStarted::class,
            StepStarted::class,
            StepFinished::class,
            FlowFinished::class,
        ).inOrder()
        assertThat(execution.events.map { it.flowId }.distinct()).containsExactly("flow.yaml")
    }

    @Test
    fun `a step carries its command's id, file and line`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """

        val execution = execute(flow, FakeDevice())

        val started = execution.events.filterIsInstance<StepStarted>()
        assertThat(started).hasSize(1)
        val step = started.single()
        assertThat(step.commandId).isEqualTo("/commands/0")
        assertThat(step.name).isEqualTo("tapOn")
        // The workspace is gone by now, so the file is compared by its name.
        assertThat(step.file.fileName.toString()).isEqualTo("flow.yaml")
        assertThat(step.startLine).isEqualTo(3)
        assertThat(step.parentStepId).isNull()
        assertThat(step.stepId).isEqualTo(0)
    }

    @Test
    fun `an element waits up to 5000 ms and for stability by default`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A", timeoutMs = 5000, stable = true)))
    }

    @Test
    fun `stable false reaches the step`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                stable: false
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A", stable = false)))
    }

    @Test
    fun `an asserted element waits up to 5000 ms and for stability by default`() {
        val flow = """
            appId: com.example
            ---
            - assertVisible: Welcome
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps)
            .containsExactly(AssertVisibleStep(element(text = "Welcome", timeoutMs = 5000, stable = true)))
    }

    @Test
    fun `text matches the shown text, the accessibility label or the placeholder`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: Login
        """
        val device = FakeDevice()

        execute(flow, device)

        // Written with device-core's own values: what `text:` matches is what this case pins.
        val shownLabelOrPlaceholder = Selector.AnyOf(
            listOf(
                Selector.Text("Login", Match.PATTERN, ignoreCase = true, source = TextSource.TEXT),
                Selector.Text("Login", Match.PATTERN, ignoreCase = true, source = TextSource.LABEL),
                Selector.Text("Login", Match.PATTERN, ignoreCase = true, source = TextSource.PLACEHOLDER),
            ),
        )
        assertThat(device.steps).containsExactly(TapOnStep(shownLabelOrPlaceholder.still(withinMs = 5000)))
    }

    @Test
    fun `visibleText, accessibilityLabel and placeholder each match their own source only`() {
        val byVisibleText = """
            appId: com.example
            ---
            - tapOn:
                visibleText: Login
        """
        val byAccessibilityLabel = """
            appId: com.example
            ---
            - tapOn:
                accessibilityLabel: Login
        """
        val byPlaceholder = """
            appId: com.example
            ---
            - tapOn:
                placeholder: Login
        """
        val seen = listOf(byVisibleText, byAccessibilityLabel, byPlaceholder).map { flow ->
            val device = FakeDevice()
            execute(flow, device)
            device.steps
        }

        // Written with device-core's own values: what each key matches is what this case pins.
        assertThat(seen).containsExactly(
            listOf<DeviceStep>(
                TapOnStep(Selector.Text("Login", Match.PATTERN, ignoreCase = true, source = TextSource.TEXT).still(withinMs = 5000)),
            ),
            listOf<DeviceStep>(
                TapOnStep(Selector.Text("Login", Match.PATTERN, ignoreCase = true, source = TextSource.LABEL).still(withinMs = 5000)),
            ),
            listOf<DeviceStep>(
                TapOnStep(
                    Selector.Text("Login", Match.PATTERN, ignoreCase = true, source = TextSource.PLACEHOLDER).still(withinMs = 5000),
                ),
            ),
        ).inOrder()
    }

    @Test
    fun `a command's description key is the step's description`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                description: Open the menu
        """

        val execution = execute(flow, FakeDevice())

        assertThat(execution.steps).containsExactly(StepSummary("Open the menu", Passed))
    }

    @Test
    fun `step ids count up from zero`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn: B
            - tapOn: C
        """

        val execution = execute(flow, FakeDevice())

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.stepId }).containsExactly(0, 1, 2).inOrder()
    }

    @Test
    fun `an unexpected throw is an internal error and the flow is Errored`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice { throw IllegalStateException("boom") }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, INTERNAL_ERROR))
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
    }

    @Test
    fun `an unavailable device gives Errored`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(DeviceUnavailable(DEVICE_UNAVAILABLE, "the device is gone")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, DEVICE_UNAVAILABLE))
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.failure).isEqualTo(DeviceUnavailable(DEVICE_UNAVAILABLE, "the device is gone"))
    }

    @Test
    fun `the step outcome and the event's failure agree`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val notFound = ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")
        val device = FakeDevice(TapOnStep(element(text = "A")) to StepOutcome.Failed(notFound))

        val execution = execute(flow, device)

        val finished = execution.events.filterIsInstance<StepFinished>()
        assertThat(finished).hasSize(1)
        assertThat(finished.single().outcome).isEqualTo(StepOutcome.Failed(notFound))
        assertThat(finished.single().failure).isEqualTo(notFound)
    }

    /** The clock is put over the port the execution built, the way a case about teardown puts one over another port. */
    @Test
    fun `every event is stamped with the time the clock port gives`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val noon = Instant.parse("2027-01-01T12:00:00Z")

        val execution = execute(flow, FakeDevice(), ports = { it.copy(clock = Clock { noon }) })

        val stamps = execution.events.filterNot { it is ArtifactWritten }.map { event ->
            when (event) {
                is FlowStarted -> event.startedAt
                is StepStarted -> event.startedAt
                is StepFinished -> event.finishedAt
                is FlowFinished -> event.finishedAt
                is ArtifactWritten -> null
            }
        }
        assertThat(stamps).containsExactly(noon, noon, noon, noon)
    }

    @Test
    fun `a description that is a script is evaluated on the step`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                description: ${'$'}{"Open " + WHAT}
        """

        val execution = execute(flow, FakeDevice(), env = mapOf("WHAT" to "the menu"))

        assertThat(execution.steps).containsExactly(StepSummary("Open the menu", Passed))
    }
}
