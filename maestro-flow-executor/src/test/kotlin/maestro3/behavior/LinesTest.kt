package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import org.junit.jupiter.api.Test

/** The `lines` option: which top-level commands a range of lines selects. */
class LinesTest {

    @Test
    fun `lines executes the top-level commands that start in the range, with hooks off`() {
        // The commands are on lines 7 to 11.
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: One
            - tapOn: Two
            - tapOn: Three
            - tapOn: Four
            - tapOn: Five
        """
        val device = FakeDevice()

        val execution = execute(flow, device, options = { it.copy(lines = 8..9) })

        assertThat(device.steps).containsExactly(TapOnStep(element(text = "Two")), TapOnStep(element(text = "Three"))).inOrder()
        val ids = execution.events.filterIsInstance<StepStarted>().map { it.commandId }
        assertThat(ids).containsExactly("/commands/1", "/commands/2").inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `lines refers to the text when text is set`() {
        // The file on disk has a command on each of lines 3 to 5. In the text, line 5 is another command.
        val onDisk = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn: B
            - tapOn: C
        """
        val text = """
            appId: com.example
            ---
            # The text has two lines the file does not.
            # So its first command is on line 5.
            - tapOn: X
            - tapOn: Y
            - tapOn: Z
        """
        val device = FakeDevice()

        val execution = execute(
            onDisk,
            device,
            options = { it.copy(lines = 5..5) },
            flowFile = { it.copy(text = text.trimIndent()) },
        )

        assertThat(device.steps).containsExactly(TapOnStep(element(text = "X")))
        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.startLine }).containsExactly(5)
    }

    @Test
    fun `a command that starts before the range and ends inside it is not included`() {
        // The fourth command starts on line 6 and ends on line 7. The fifth is on line 8.
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn: B
            - tapOn: C
            - tapOn:
                text: D
            - tapOn: E
        """
        val device = FakeDevice()

        val execution = execute(flow, device, options = { it.copy(lines = 7..8) })

        assertThat(device.steps).containsExactly(TapOnStep(element(text = "E")))
        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.startLine }).containsExactly(8)
    }

    @Test
    fun `with lines a subflow executes whole, its hooks included`() {
        // The runFlow is on line 3. In the subflow, the hooks' commands and its own are on lines 2 to 6.
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
            - tapOn: Z
        """
        val sub = """
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val device = FakeDevice()

        val execution = execute(flow, device, files = mapOf("sub.yaml" to sub), options = { it.copy(lines = 3..3) })

        assertThat(device.steps).containsExactly(
            TapOnStep(element(text = "S")),
            TapOnStep(element(text = "A")),
            TapOnStep(element(text = "C")),
        ).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `with lines the commands inside a selected command are not held to the range`() {
        // The repeat starts on line 3. The commands inside it are on lines 6 and 7.
        val flow = """
            appId: com.example
            ---
            - repeat:
                times: 1
                commands:
                  - tapOn: A
                  - tapOn: B
            - tapOn: Z
        """
        val device = FakeDevice()

        val execution = execute(flow, device, options = { it.copy(lines = 3..3) })

        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")), TapOnStep(element(text = "B"))).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `with lines what the flow left open is still stopped and the app is still asked about a crash`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn: B
        """
        val device = FakeDevice()

        execute(flow, device, options = { it.copy(lines = 4..4) })

        assertThat(device.steps).containsExactly(TapOnStep(element(text = "B")))
        assertThat(device.calls).containsExactly("perform", "stopOpen", "crash").inOrder()
    }
}
