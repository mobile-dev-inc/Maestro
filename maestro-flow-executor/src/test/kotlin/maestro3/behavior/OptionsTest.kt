package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.OPTION_NOT_BUILT
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.SCRIPT_PROXY_UNUSABLE
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import org.junit.jupiter.api.Test
import java.net.URI

/** The options the spike does not build, and the proxy for a script's HTTP requests. */
class OptionsTest {

    @Test
    fun `recordScreen is not built and ends the execution before the first step`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice()

        val execution = execute(flow, device, options = { it.copy(recordScreen = true) })

        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.failure?.code).isEqualTo(OPTION_NOT_BUILT)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.events.filter { it is FlowStarted || it is StepStarted }).isEmpty()
        assertThat(device.steps).isEmpty()
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
    }

    @Test
    fun `captureDeviceLogs is not built and ends the execution before the first step`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice()

        val execution = execute(flow, device, options = { it.copy(captureDeviceLogs = true) })

        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.failure?.code).isEqualTo(OPTION_NOT_BUILT)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.events.filter { it is FlowStarted || it is StepStarted }).isEmpty()
        assertThat(device.steps).isEmpty()
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
    }

    /** In turn: a scheme the engine does not speak, no port, a path, and a user and password. */
    @Test
    fun `an unusable script proxy ends the execution before the first step`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val unusable = listOf(
            URI("socks5://x:1"),
            URI("http://proxy"),
            URI("http://proxy:8080/path"),
            URI("http://u:p@proxy:8080"),
        )

        unusable.forEach { proxy ->
            val device = FakeDevice()

            val execution = execute(flow, device, options = { it.copy(scriptHttpProxy = proxy) })

            assertThat(execution.failure).isInstanceOf(InternalError::class.java)
            assertThat(execution.failure?.code).isEqualTo(SCRIPT_PROXY_UNUSABLE)
            assertThat(execution.verdict).isEqualTo(Verdict.Errored)
            assertThat(execution.events.filterIsInstance<StepStarted>()).isEmpty()
            assertThat(device.steps).isEmpty()
            assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
        }
    }

    @Test
    fun `a usable proxy is accepted`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice()

        val proxy = URI("http://proxy.example.com:8080")

        val execution = execute(flow, device, options = { it.copy(scriptHttpProxy = proxy) })

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
    }

    @Test
    fun `an https proxy is accepted`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice()

        val proxy = URI("https://proxy.example.com:8443")

        val execution = execute(flow, device, options = { it.copy(scriptHttpProxy = proxy) })

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
    }
}
