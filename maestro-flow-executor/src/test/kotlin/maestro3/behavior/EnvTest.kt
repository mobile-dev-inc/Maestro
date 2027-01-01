package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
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
}
