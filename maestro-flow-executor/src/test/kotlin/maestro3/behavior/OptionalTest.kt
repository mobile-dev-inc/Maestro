package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FailureCodes.APP_CRASHED
import maestro.flowexecutor.contract.FailureCodes.DEVICE_UNAVAILABLE
import maestro.flowexecutor.contract.FailureCodes.INTERNAL_ERROR
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.Ended.Failed
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.behavior.Ended.Warned
import maestro.flowexecutor.maestro3.commands.InputTextStep
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.COMMAND_UNSUPPORTED
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import org.junit.jupiter.api.Test

/** What `optional` absorbs and what it does not. */
class OptionalTest {

    @Test
    fun `optional turns a missing element into a warning`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: Dismiss
                optional: true
            - tapOn: Continue
        """
        val device = FakeDevice(
            TapOnStep(element(text = "Dismiss")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "Dismiss"""", Warned, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "Continue"""", Passed),
        ).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    /** A warning keeps what it was a warning of: the event of a `Warned` step carries the failure. */
    @Test
    fun `a warned step's event carries the failure it absorbed`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: Dismiss
                optional: true
        """
        val notFound = ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")
        val device = FakeDevice(TapOnStep(element(text = "Dismiss")) to StepOutcome.Failed(notFound))

        val execution = execute(flow, device)

        val finished = execution.events.filterIsInstance<StepFinished>()
        assertThat(finished).hasSize(1)
        assertThat(finished.single().outcome).isEqualTo(StepOutcome.Warned(notFound))
        assertThat(finished.single().failure).isEqualTo(notFound)
    }

    /** The step fails while its values are evaluated, which is before `optional` is applied to anything. */
    @Test
    fun `an optional step whose value cannot be evaluated fails`() {
        val flow = """
            appId: com.example
            ---
            - inputText:
                text: ${'$'}{null.x}
                optional: true
        """

        val execution = execute(flow, FakeDevice())

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("inputText")
        assertThat(execution.steps.map { it.outcome to it.failureCode }).containsExactly(Failed to SCRIPT_THREW)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    /** The script fails after the step's values were evaluated, so this is the failure `optional` is applied to. */
    @Test
    fun `optional on runScript does not absorb a script that throws`() {
        val flow = """
            appId: com.example
            ---
            - runScript:
                file: boom.js
                optional: true
            - tapOn: After
        """
        val device = FakeDevice()

        val execution = execute(flow, device, files = mapOf("boom.js" to """throw new Error("no")"""))

        assertThat(execution.steps).containsExactly(StepSummary("runScript boom.js", Failed, SCRIPT_THREW))
        assertThat(device.steps).isEmpty()
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `optional does not absorb a crash`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                optional: true
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(AppCrashed(APP_CRASHED, "the app crashed")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, APP_CRASHED))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `optional does not absorb an unavailable device`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                optional: true
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(DeviceUnavailable(DEVICE_UNAVAILABLE, "the device is gone")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, DEVICE_UNAVAILABLE))
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
    }

    @Test
    fun `optional does not absorb an unsupported command`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                optional: true
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(FlowInvalid(COMMAND_UNSUPPORTED, "not built on this platform")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, COMMAND_UNSUPPORTED))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `optional does not absorb an internal error`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                optional: true
        """
        val device = FakeDevice { throw IllegalStateException("boom") }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, INTERNAL_ERROR))
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
    }

    @Test
    fun `optional on inputText warns when typing fails`() {
        val flow = """
            appId: com.example
            ---
            - inputText:
                text: hello
                optional: true
        """
        val device = FakeDevice(
            InputTextStep("hello") to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""inputText "hello"""", Warned, ELEMENT_NOT_FOUND))
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `a warned step does not stop the list it is in`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                optional: true
            - tapOn: B
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "A"""", Warned, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "B"""", Passed),
        ).inOrder()
        assertThat(device.steps).containsExactly(
            TapOnStep(element(text = "A")),
            TapOnStep(element(text = "B")),
        ).inOrder()
    }

    @Test
    fun `optional from a script`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                optional: ${'$'}{IS_CI}
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device, env = mapOf("IS_CI" to "true"))

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Warned, ELEMENT_NOT_FOUND))
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }
}
