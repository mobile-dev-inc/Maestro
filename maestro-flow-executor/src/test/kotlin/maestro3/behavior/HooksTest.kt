package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.commandAt
import maestro.flowexecutor.maestro3.behavior.Ended.Failed
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.behavior.Ended.Skipped
import maestro.flowexecutor.maestro3.behavior.Ended.Warned
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import org.junit.jupiter.api.Test

/**
 * `onFlowStart` and `onFlowComplete`, at the top level and in a subflow: the order they execute in, what a
 * failure in one does to the rest, and the ids and parents their steps carry.
 */
class HooksTest {

    @Test
    fun `onFlowStart executes before the commands and onFlowComplete after`() {
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(device.steps).containsExactly(
            TapOnStep(element(text = "S")),
            TapOnStep(element(text = "A")),
            TapOnStep(element(text = "C")),
        ).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `a failed onFlowStart skips the commands and onFlowComplete still executes`() {
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "S")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(device.steps).containsExactly(TapOnStep(element(text = "S")), TapOnStep(element(text = "C"))).inOrder()
        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "S"""", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "C"""", Passed),
        ).inOrder()
        assertThat(execution.failure).isEqualTo(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched"))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `onFlowComplete executes after a failed command`() {
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(device.steps).containsExactly(
            TapOnStep(element(text = "S")),
            TapOnStep(element(text = "A")),
            TapOnStep(element(text = "C")),
        ).inOrder()
        assertThat(execution.failure?.code).isEqualTo(ELEMENT_NOT_FOUND)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `a failed onFlowComplete fails a flow whose commands passed`() {
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val notFound = ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")
        val device = FakeDevice(TapOnStep(element(text = "C")) to StepOutcome.Failed(notFound))

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "S"""", Passed),
            StepSummary("""tapOn "A"""", Passed),
            StepSummary("""tapOn "C"""", Failed, ELEMENT_NOT_FOUND),
        ).inOrder()
        assertThat(execution.failure).isEqualTo(notFound)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    /**
     * Both hooks fail and no command does, so "a failure of the commands wins" cannot pass this. The body's
     * failure before a hook's is `the first of two failures decides the verdict`, in `CrashAndCancelTest`.
     */
    @Test
    fun `the first failure in lifecycle order decides`() {
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "S")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "S is not there")),
            TapOnStep(element(text = "C")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "C is not there")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "S"""", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "C"""", Failed, ELEMENT_NOT_FOUND),
        ).inOrder()
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "S")), TapOnStep(element(text = "C"))).inOrder()
        assertThat(execution.failure).isEqualTo(ExpectationFailed(ELEMENT_NOT_FOUND, "S is not there"))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `a skipped or warned step does not fail a hook`() {
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn:
                  text: S
                  optional: true
              - runFlow:
                  when:
                    true: ${'$'}{false}
                  commands:
                    - tapOn: Never
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "S")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "S"""", Warned, ELEMENT_NOT_FOUND),
            StepSummary("runFlow (inline)", Skipped),
            StepSummary("""tapOn "A"""", Passed),
        ).inOrder()
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "S")), TapOnStep(element(text = "A"))).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `a hook gets no step and its commands have no parent`() {
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """

        val execution = execute(flow)

        val started = execution.events.filterIsInstance<StepStarted>()
        assertThat(started.map { it.name }).containsExactly("tapOn", "tapOn", "tapOn")
        assertThat(started.map { it.parentStepId }).containsExactly(null, null, null)
    }

    @Test
    fun `hook command ids are the ones readFlow gives`() {
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """

        val execution = execute(flow)

        val started = execution.events.filterIsInstance<StepStarted>()
        assertThat(started.map { it.commandId }).containsExactly("/onFlowStart/0", "/commands/0", "/onFlowComplete/0").inOrder()
        val info = read(flow)
        val resolved = started.map { info.commandAt(it.commandId)?.id }
        assertThat(resolved).containsExactly("/onFlowStart/0", "/commands/0", "/onFlowComplete/0").inOrder()
        assertThat(started.map { info.commandAt(it.commandId)?.startLine }).containsExactly(3, 7, 5).inOrder()
    }

    @Test
    fun `a subflow's hooks execute around its commands, under the runFlow step`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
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

        val execution = execute(flow, device, files = mapOf("sub.yaml" to sub))

        assertThat(device.steps).containsExactly(
            TapOnStep(element(text = "S")),
            TapOnStep(element(text = "A")),
            TapOnStep(element(text = "C")),
        ).inOrder()
        val started = execution.events.filterIsInstance<StepStarted>()
        assertThat(started.map { it.commandId }).containsExactly(
            "/commands/0",
            "/commands/0/subflow/onFlowStart/0",
            "/commands/0/subflow/commands/0",
            "/commands/0/subflow/onFlowComplete/0",
        ).inOrder()
        val runFlow = started.first().stepId
        assertThat(started.map { it.parentStepId }).containsExactly(null, runFlow, runFlow, runFlow).inOrder()
    }

    @Test
    fun `a subflow's onFlowComplete executes when its command fails`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
        """
        val sub = """
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device, files = mapOf("sub.yaml" to sub))

        assertThat(device.steps).containsExactly(
            TapOnStep(element(text = "S")),
            TapOnStep(element(text = "A")),
            TapOnStep(element(text = "C")),
        ).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `a subflow's failed onFlowStart skips its commands and its onFlowComplete still executes`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
        """
        val sub = """
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "S")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device, files = mapOf("sub.yaml" to sub))

        assertThat(device.steps).containsExactly(TapOnStep(element(text = "S")), TapOnStep(element(text = "C"))).inOrder()
        assertThat(execution.steps).containsExactly(
            StepSummary("runFlow sub.yaml", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "S"""", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "C"""", Passed),
        ).inOrder()
    }

    @Test
    fun `readFlow and execute give a command the same id`() {
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - repeat:
                times: 2
                commands:
                  - tapOn: Next
            - runFlow: sub.yaml
        """
        val files = mapOf("sub.yaml" to "- tapOn: A")

        val execution = execute(flow, files = files)

        val started = execution.events.filterIsInstance<StepStarted>()
        assertThat(started.map { it.commandId }).containsExactly(
            "/onFlowStart/0",
            "/commands/0",
            "/commands/0/subcommands/0",
            "/commands/0/subcommands/0",
            "/commands/1",
            "/commands/1/subflow/commands/0",
            "/onFlowComplete/0",
        ).inOrder()
        assertThat(started.map { it.startLine }).containsExactly(3, 7, 10, 10, 11, 1, 5).inOrder()
        val info = read(flow, files)
        val commands = started.map { info.commandAt(it.commandId) }
        assertThat(commands.map { it?.id }).isEqualTo(started.map { it.commandId })
        assertThat(commands.map { it?.name }).isEqualTo(started.map { it.name })
        assertThat(commands.map { it?.startLine }).isEqualTo(started.map { it.startLine })
        assertThat(commands.map { it?.file?.fileName }).isEqualTo(started.map { it.file.fileName })
    }
}
