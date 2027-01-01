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
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.COMMAND_UNSUPPORTED
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/** `retry`: which failures get another attempt, how many, and what the `retry` step and the attempts report. */
class RetryTest {

    /** The body is two commands and the second fails once, so "the body again" is A and B, not B alone. */
    @Test
    fun `retry executes the body again after an expectation failure`() {
        val flow = """
            appId: com.example
            ---
            - retry:
                maxRetries: 2
                commands:
                  - tapOn: A
                  - tapOn: B
        """
        val tapsOnB = AtomicInteger()
        val device = FakeDevice { step ->
            if (step == TapOnStep(element(text = "B")) && tapsOnB.incrementAndGet() == 1) {
                StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched"))
            } else {
                StepOutcome.Passed
            }
        }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("retry up to 2 times", Passed),
            StepSummary("""tapOn "A"""", Passed),
            StepSummary("""tapOn "B"""", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "A"""", Passed),
            StepSummary("""tapOn "B"""", Passed),
        ).inOrder()
        assertThat(device.steps).containsExactly(
            TapOnStep(element(text = "A")),
            TapOnStep(element(text = "B")),
            TapOnStep(element(text = "A")),
            TapOnStep(element(text = "B")),
        ).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(execution.failure).isNull()
    }

    @Test
    fun `a failed attempt's step stays Failed and the retry step takes the last attempt's outcome`() {
        val flow = """
            appId: com.example
            ---
            - retry:
                maxRetries: 2
                commands:
                  - tapOn: A
        """
        val notFound = ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")
        val taps = AtomicInteger()
        val device =
            FakeDevice { if (taps.incrementAndGet() == 1) StepOutcome.Failed(notFound) else StepOutcome.Passed }

        val execution = execute(flow, device)

        val started = execution.events.filterIsInstance<StepStarted>()
        assertThat(started.map { it.commandId }).containsExactly(
            "/commands/0",
            "/commands/0/subcommands/0",
            "/commands/0/subcommands/0",
        ).inOrder()
        val outcomes = execution.events.filterIsInstance<StepFinished>().associate { it.stepId to it.outcome }
        assertThat(started.map { outcomes[it.stepId] }).containsExactly(
            StepOutcome.Passed,
            StepOutcome.Failed(notFound),
            StepOutcome.Passed,
        ).inOrder()
    }

    @Test
    fun `retry gives up after maxRetries with the last failure`() {
        val flow = """
            appId: com.example
            ---
            - retry:
                maxRetries: 2
                commands:
                  - tapOn: A
        """
        val taps = AtomicInteger()
        val device = FakeDevice {
            StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched, attempt ${taps.incrementAndGet()}"))
        }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("retry up to 2 times", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND),
        ).inOrder()
        val retryStep = execution.events.filterIsInstance<StepStarted>().first().stepId
        val retryFinished = execution.events.filterIsInstance<StepFinished>().single { it.stepId == retryStep }
        assertThat(retryFinished.failure).isEqualTo(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched, attempt 3"))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `retry does not retry a crash`() {
        val flow = """
            appId: com.example
            ---
            - retry:
                maxRetries: 2
                commands:
                  - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(AppCrashed(APP_CRASHED, "the app crashed")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("retry up to 2 times", Failed, APP_CRASHED),
            StepSummary("""tapOn "A"""", Failed, APP_CRASHED),
        ).inOrder()
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
    }

    @Test
    fun `retry does not retry an unsupported command`() {
        val flow = """
            appId: com.example
            ---
            - retry:
                maxRetries: 2
                commands:
                  - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(FlowInvalid(COMMAND_UNSUPPORTED, "not built on this platform")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("retry up to 2 times", Failed, COMMAND_UNSUPPORTED),
            StepSummary("""tapOn "A"""", Failed, COMMAND_UNSUPPORTED),
        ).inOrder()
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
    }

    @Test
    fun `retry does not retry a script failure`() {
        val flow = """
            appId: com.example
            ---
            - retry:
                maxRetries: 2
                commands:
                  - inputText: ${'$'}{null.x}
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        val names = execution.events.filterIsInstance<StepStarted>().map { it.name }
        assertThat(names).containsExactly("retry", "inputText").inOrder()
        val ended = execution.steps.map { it.outcome to it.failureCode }
        assertThat(ended).containsExactly(Failed to SCRIPT_THREW, Failed to SCRIPT_THREW)
        assertThat(device.steps).isEmpty()
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `retry does not retry an unavailable device`() {
        val flow = """
            appId: com.example
            ---
            - retry:
                maxRetries: 2
                commands:
                  - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(DeviceUnavailable(DEVICE_UNAVAILABLE, "the device is gone")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("retry up to 2 times", Failed, DEVICE_UNAVAILABLE),
            StepSummary("""tapOn "A"""", Failed, DEVICE_UNAVAILABLE),
        ).inOrder()
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
    }

    @Test
    fun `retry does not retry an internal error`() {
        val flow = """
            appId: com.example
            ---
            - retry:
                maxRetries: 2
                commands:
                  - tapOn: A
        """
        val device = FakeDevice { throw IllegalStateException("boom") }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("retry up to 2 times", Failed, INTERNAL_ERROR),
            StepSummary("""tapOn "A"""", Failed, INTERNAL_ERROR),
        ).inOrder()
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
    }

    @Test
    fun `retry zero times executes the body once`() {
        val flow = """
            appId: com.example
            ---
            - retry:
                maxRetries: 0
                commands:
                  - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("retry", "tapOn").inOrder()
        val ended = execution.steps.map { it.outcome to it.failureCode }
        assertThat(ended).containsExactly(Failed to ELEMENT_NOT_FOUND, Failed to ELEMENT_NOT_FOUND)
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    /** The attempts are used up first: `optional` is applied to what the `retry` ends with. */
    @Test
    fun `optional on retry absorbs the expectation failure it ends with`() {
        val flow = """
            appId: com.example
            ---
            - retry:
                maxRetries: 1
                optional: true
                commands:
                  - tapOn: Next
            - tapOn: After
        """
        val device = FakeDevice(
            TapOnStep(element(text = "Next")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("retry up to 1 times", Warned, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "Next"""", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "Next"""", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "After"""", Passed),
        ).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }
}
