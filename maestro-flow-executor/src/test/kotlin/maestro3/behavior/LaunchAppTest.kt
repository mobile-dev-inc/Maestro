package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import dev.mobile.devicecore.prototype.api.AppId
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.behavior.Ended.Warned
import maestro.flowexecutor.maestro3.commands.LaunchAppStep
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.APP_ID_MISSING
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.APP_LAUNCH_FAILED
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.VALUE_INVALID
import org.junit.jupiter.api.Test

/** Which app `launchApp` starts, where a flow's app id comes from, and what a missing or failed one gives. */
class LaunchAppTest {

    @Test
    fun `launchApp with no app launches the flow's app`() {
        val flow = """
            appId: com.example
            ---
            - launchApp
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(LaunchAppStep(AppId("com.example")))
    }

    /** A colon with nothing after it is the command's name alone, on every command. */
    @Test
    fun `launchApp with a colon and no value launches the flow's app`() {
        val flow = """
            appId: com.example
            ---
            - launchApp: com.other
            - launchApp:
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(LaunchAppStep(AppId("com.other")), LaunchAppStep(AppId("com.example"))).inOrder()
    }

    @Test
    fun `a script sits anywhere in an app id`() {
        val flow = """
            appId: com.${'$'}{X}
            ---
            - launchApp
            - launchApp: ${'$'}{X}.app
            - launchApp:
                appId: com.${'$'}{X}.two
        """
        val device = FakeDevice()

        execute(flow, device, env = mapOf("X" to "example"))

        assertThat(device.steps).containsExactly(
            LaunchAppStep(AppId("com.example")),
            LaunchAppStep(AppId("example.app")),
            LaunchAppStep(AppId("com.example.two")),
        ).inOrder()
    }

    @Test
    fun `launchApp can name another app`() {
        val flow = """
            appId: com.example
            ---
            - launchApp: com.other
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(device.steps).containsExactly(LaunchAppStep(AppId("com.other")))
        assertThat(execution.steps).containsExactly(StepSummary("launchApp com.other", Passed))
    }

    @Test
    fun `a flow that names no app takes it from the options`() {
        val unsaved = """
            - launchApp
        """
        val device = FakeDevice()

        execute(unsaved, device, options = { it.copy(appId = "com.opt") }, flowFile = { it.copy(text = unsaved.trimIndent()) })

        assertThat(device.steps).containsExactly(LaunchAppStep(AppId("com.opt")))
    }

    /** The option is for a flow that names no app. It does not replace the app of a flow that names one. */
    @Test
    fun `the flow's own app wins over the one in the options`() {
        val flow = """
            appId: com.example
            ---
            - launchApp
        """
        val device = FakeDevice()

        val execution = execute(flow, device, options = { it.copy(appId = "com.opt") })

        assertThat(device.steps).containsExactly(LaunchAppStep(AppId("com.example")))
        assertThat(execution.events.filterIsInstance<FlowStarted>().map { it.appId }).containsExactly("com.example")
    }

    @Test
    fun `a flow with no app anywhere fails before the first step`() {
        val unsaved = """
            - launchApp
        """
        val device = FakeDevice()

        val execution = execute(unsaved, device, flowFile = { it.copy(text = unsaved.trimIndent()) })

        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(execution.failure).isInstanceOf(FlowInvalid::class.java)
        assertThat(execution.failure?.code).isEqualTo(APP_ID_MISSING)
        assertThat(execution.events.filterIsInstance<FlowStarted>()).isEmpty()
        assertThat(execution.events.filterIsInstance<StepStarted>()).isEmpty()
        assertThat(execution.events.filterIsInstance<FlowFinished>()).hasSize(1)
        assertThat(device.steps).isEmpty()
    }

    @Test
    fun `a blank app id is the flow's mistake, not a crash of the executor`() {
        val flow = """
            appId: ${'$'}{APP}
            ---
            - launchApp
        """
        val device = FakeDevice()

        val execution = execute(flow, device, env = mapOf("APP" to " "))

        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(execution.failure).isInstanceOf(FlowInvalid::class.java)
        assertThat(execution.failure?.code).isEqualTo(VALUE_INVALID)
        assertThat(execution.events.filterIsInstance<FlowFinished>()).hasSize(1)
        assertThat(execution.events.filterIsInstance<FlowStarted>()).isEmpty()
        assertThat(execution.manifest).isNotNull()
        assertThat(device.steps).isEmpty()
    }

    @Test
    fun `a failed launch is an expectation failure that optional absorbs`() {
        val flow = """
            appId: com.example
            ---
            - launchApp:
                optional: true
        """
        val device = FakeDevice(
            LaunchAppStep(AppId("com.example")) to StepOutcome.Failed(ExpectationFailed(APP_LAUNCH_FAILED, "the app did not launch")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("launchApp com.example", Warned, APP_LAUNCH_FAILED))
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }
}
