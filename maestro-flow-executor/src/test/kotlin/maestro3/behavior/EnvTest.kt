package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.commands.InputTextStep
import org.junit.jupiter.api.Test

/** Which variables a flow's scripts see, and which value wins when two places set one. */
class EnvTest {

    @Test
    fun `external env wins over the flow's env`() {
        val flow = """
            appId: com.example
            env:
              X: flow
            ---
            - inputText: ${'$'}{X}
        """
        val device = FakeDevice()

        execute(flow, device, env = mapOf("X" to "ext"))

        assertThat(device.steps).containsExactly(InputTextStep("ext"))
    }

    @Test
    fun `the flow's env is used when nothing external sets it`() {
        val flow = """
            appId: com.example
            env:
              X: flow
            ---
            - inputText: ${'$'}{X}
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(InputTextStep("flow"))
    }

    @Test
    fun `the flow's env can read external env`() {
        val flow = """
            appId: com.example
            env:
              GREETING: "hi ${'$'}{NAME}"
            ---
            - inputText: ${'$'}{GREETING}
        """
        val device = FakeDevice()

        execute(flow, device, env = mapOf("NAME" to "Ann"))

        assertThat(device.steps).containsExactly(InputTextStep("hi Ann"))
    }

    @Test
    fun `MAESTRO_FILENAME is set`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{MAESTRO_FILENAME}
        """
        val device = FakeDevice()

        execute(flow, device)

        // The harness writes the flow as flow.yaml.
        assertThat(device.steps).containsExactly(InputTextStep("flow"))
    }

    @Test
    fun `the executor adds nothing else from the process`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{HOME || "unset"}
        """
        val device = FakeDevice()

        execute(flow, device)

        // HOME is set for the process the tests run in, and nothing passes it to the execution.
        assertThat(System.getenv("HOME")).isNotEmpty()
        assertThat(device.steps).containsExactly(InputTextStep("unset"))
    }

    @Test
    fun `a value in the flow's env can read one written before it`() {
        val flow = """
            appId: com.example
            env:
              FIRST: one
              BOTH: "${'$'}{FIRST} two"
            ---
            - inputText: ${'$'}{BOTH}
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(InputTextStep("one two"))
    }

    /** A value of the header reads a variable as the flow's scripts will read it, so what is passed in wins there too. */
    @Test
    fun `a value in the flow's env reads external env over one written before it`() {
        val flow = """
            appId: com.example
            env:
              WHO: flow
              GREETING: "hi ${'$'}{WHO}"
            ---
            - inputText: ${'$'}{GREETING}
        """
        val device = FakeDevice()

        execute(flow, device, env = mapOf("WHO" to "ext"))

        assertThat(device.steps).containsExactly(InputTextStep("hi ext"))
    }

    @Test
    fun `a value in the flow's env that cannot be evaluated ends the flow before it starts`() {
        val flow = """
            appId: com.example
            env:
              GREETING: ${'$'}{missing.name}
            ---
            - inputText: ${'$'}{GREETING}
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(execution.failure).isInstanceOf(ScriptFailed::class.java)
        assertThat(execution.failure?.code).isEqualTo(SCRIPT_THREW)
        assertThat(execution.events.filterIsInstance<FlowStarted>()).isEmpty()
        assertThat(execution.events.filterIsInstance<StepStarted>()).isEmpty()
        assertThat(execution.events.filterIsInstance<FlowFinished>()).hasSize(1)
        assertThat(device.steps).isEmpty()
    }

    /** The name is set in all three places a subflow's variables come from: the `runFlow`'s `env`, the file's own, and outside. */
    @Test
    fun `external env wins over a subflow's own env, as it does at the top level`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                file: sub.yaml
                env:
                  WHO: passed
        """
        val sub = """
            env:
              WHO: sub
            ---
            - inputText: ${'$'}{WHO}
        """
        val device = FakeDevice()

        execute(flow, device, files = mapOf("sub.yaml" to sub), env = mapOf("WHO" to "ext"))

        assertThat(device.steps).containsExactly(InputTextStep("ext"))
    }

    @Test
    fun `a value in a subflow's env reads external env over one written before it`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
        """
        val sub = """
            env:
              WHO: sub
              GREETING: "hi ${'$'}{WHO}"
            ---
            - inputText: ${'$'}{GREETING}
        """
        val device = FakeDevice()

        execute(flow, device, files = mapOf("sub.yaml" to sub), env = mapOf("WHO" to "ext"))

        assertThat(device.steps).containsExactly(InputTextStep("hi ext"))
    }
}
