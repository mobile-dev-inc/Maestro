package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.behavior.Ended.Warned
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
}
