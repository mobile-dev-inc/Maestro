package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowOptions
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
        val device = FakeDevice()

        val execution = execute(FLOW, device, options = { it.copy(recordScreen = true) })

        assertEndedBeforeTheFirstStep(execution, device, OPTION_NOT_BUILT)
    }

    @Test
    fun `captureDeviceLogs is not built and ends the execution before the first step`() {
        val device = FakeDevice()

        val execution = execute(FLOW, device, options = { it.copy(captureDeviceLogs = true) })

        assertEndedBeforeTheFirstStep(execution, device, OPTION_NOT_BUILT)
    }

    /**
     * In turn: a scheme the engine does not speak, no port, a path, and a user and password. The last is not on
     * the design's list. It is refused because the contract says credentials do not belong in the URI.
     */
    @Test
    fun `an unusable script proxy ends the execution before the first step`() {
        val unusable = listOf(
            URI("socks5://x:1"),
            URI("http://proxy"),
            URI("http://proxy:8080/path"),
            URI("http://u:p@proxy:8080"),
        )

        unusable.forEach { proxy ->
            val device = FakeDevice()

            val execution = execute(FLOW, device, options = { it.copy(scriptHttpProxy = proxy) })

            assertEndedBeforeTheFirstStep(execution, device, SCRIPT_PROXY_UNUSABLE)
        }
    }

    /** `http://:8080` has a scheme and a port and names no machine. */
    @Test
    fun `a script proxy with no host ends the execution before the first step`() {
        val device = FakeDevice()

        val execution = execute(FLOW, device, options = { it.copy(scriptHttpProxy = URI("http://:8080")) })

        assertEndedBeforeTheFirstStep(execution, device, SCRIPT_PROXY_UNUSABLE)
    }

    /**
     * A URI takes any number for a port. In turn: one past the last port there is, and 0, which is no port a
     * proxy can be reached on.
     */
    @Test
    fun `a script proxy whose port is out of range ends the execution before the first step`() {
        listOf(URI("http://proxy.example.com:65536"), URI("http://proxy.example.com:0")).forEach { proxy ->
            val device = FakeDevice()

            val execution = execute(FLOW, device, options = { it.copy(scriptHttpProxy = proxy) })

            assertEndedBeforeTheFirstStep(execution, device, SCRIPT_PROXY_UNUSABLE)
        }
    }

    /**
     * The same for each option that ends an execution: no step, an `InternalError` with the option's code, the
     * verdict `Errored`, `FlowFinished` sent and the manifest written. Whether `FlowStarted` fired is not held:
     * the contract withholds it only for a flow that does not load, and says nothing of an option.
     */
    private fun assertEndedBeforeTheFirstStep(execution: Execution, device: FakeDevice, code: String) {
        assertThat(execution.events.filterIsInstance<StepStarted>()).isEmpty()
        assertThat(device.steps).isEmpty()
        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.failure?.code).isEqualTo(code)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
        assertThat(execution.manifest).isNotNull()
    }

    /** The three options that end an execution, each as one change to the options. */
    private val refused: List<(FlowOptions) -> FlowOptions> = listOf(
        { it.copy(recordScreen = true) },
        { it.copy(captureDeviceLogs = true) },
        { it.copy(scriptHttpProxy = URI("http://proxy")) },
    )

    @Test
    fun `an option that ends the execution sends no FlowStarted and asks nothing of the device`() {
        refused.forEach { option ->
            val device = FakeDevice()

            val execution = execute(FLOW, device, options = option)

            assertThat(execution.events.filterIsInstance<FlowStarted>()).isEmpty()
            assertThat(device.calls).isEmpty()
            assertThat(execution.outputFiles).containsAtLeast("manifest.json", "logs/maestro.log")
        }
    }

    @Test
    fun `an option that ends the execution is the failure of a flow that does not load too`() {
        val doesNotLoad = """
            appId: com.example
            ---
            - explode
        """

        refused.forEach { option ->
            val execution = execute(doesNotLoad, options = option)

            assertThat(execution.failure).isInstanceOf(InternalError::class.java)
            assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        }
    }

    @Test
    fun `the failure of an option that is not built names the option`() {
        val recording = execute(FLOW, options = { it.copy(recordScreen = true) })
        val deviceLogs = execute(FLOW, options = { it.copy(captureDeviceLogs = true) })

        assertThat(recording.failure?.message).contains("recordScreen")
        assertThat(recording.failure?.message).doesNotContain("captureDeviceLogs")
        assertThat(deviceLogs.failure?.message).contains("captureDeviceLogs")
        assertThat(deviceLogs.failure?.message).doesNotContain("recordScreen")
    }

    @Test
    fun `the failure of an unusable proxy says what is wrong with it and does not repeat the address`() {
        val noPort = execute(FLOW, options = { it.copy(scriptHttpProxy = URI("http://proxy.example.com")) })
        val address = URI("http://someone:hunter2@proxy.example.com:8080")
        val withPassword = execute(FLOW, options = { it.copy(scriptHttpProxy = address) })

        assertThat(noPort.failure?.message?.lowercase()).contains("scripthttpproxy")
        assertThat(noPort.failure?.message?.lowercase()).contains("port")
        assertThat(withPassword.failure?.message?.lowercase()).contains("scripthttpproxy")
        listOf(withPassword.failure?.message, withPassword.failure?.detail).forEach { text ->
            assertThat(text.orEmpty()).doesNotContain("hunter2")
            assertThat(text.orEmpty()).doesNotContain("proxy.example.com")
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

    /** A lone `/` after the port names no path: a client reads such an address as the same proxy. */
    @Test
    fun `a script proxy that ends with a slash is accepted`() {
        val device = FakeDevice()

        val execution =
            execute(FLOW, device, options = { it.copy(scriptHttpProxy = URI("http://proxy.example.com:8080/")) })

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
    }

    @Test
    fun `a proxy's scheme is read ignoring case`() {
        val device = FakeDevice()

        val execution =
            execute(FLOW, device, options = { it.copy(scriptHttpProxy = URI("HTTP://proxy.example.com:8080")) })

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
    }

    private companion object {
        const val FLOW = """
            appId: com.example
            ---
            - tapOn: A
        """
    }
}
