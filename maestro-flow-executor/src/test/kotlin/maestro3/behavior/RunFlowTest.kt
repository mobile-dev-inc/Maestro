package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import dev.mobile.devicecore.prototype.api.AppId
import dev.mobile.devicecore.prototype.api.absent
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FailureCodes.APP_CRASHED
import maestro.flowexecutor.contract.FailureCodes.DEVICE_UNAVAILABLE
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.Ended.Failed
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.behavior.Ended.Skipped
import maestro.flowexecutor.maestro3.behavior.Ended.Warned
import maestro.flowexecutor.maestro3.commands.AssertNotVisibleStep
import maestro.flowexecutor.maestro3.commands.AssertVisibleStep
import maestro.flowexecutor.maestro3.commands.InputTextStep
import maestro.flowexecutor.maestro3.commands.LaunchAppStep
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_STILL_VISIBLE
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.SCREEN_UNREADABLE
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.VALUE_INVALID
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import maestro.flowexecutor.maestro3.commands.selector
import org.junit.jupiter.api.Test

/** `runFlow` of a file and of inline commands, its `when` condition, its `env`, and what its step reports. */
class RunFlowTest {

    @Test
    fun `runFlow of a file executes its commands under the runFlow step`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
        """
        val device = FakeDevice()

        val execution = execute(flow, device, files = mapOf("sub.yaml" to "- tapOn: A"))

        assertThat(execution.steps).containsExactly(
            StepSummary("runFlow sub.yaml", Passed),
            StepSummary("""tapOn "A"""", Passed),
        ).inOrder()
        val started = execution.events.filterIsInstance<StepStarted>()
        assertThat(started.map { it.commandId }).containsExactly("/commands/0", "/commands/0/subflow/commands/0").inOrder()
        assertThat(started.map { it.parentStepId }).containsExactly(null, started.first().stepId).inOrder()
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
    }

    @Test
    fun `inline runFlow executes its commands under the runFlow step`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                commands:
                  - tapOn: A
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("runFlow (inline)", Passed),
            StepSummary("""tapOn "A"""", Passed),
        ).inOrder()
        val started = execution.events.filterIsInstance<StepStarted>()
        assertThat(started.map { it.commandId }).containsExactly("/commands/0", "/commands/0/subcommands/0").inOrder()
        assertThat(started.map { it.parentStepId }).containsExactly(null, started.first().stepId).inOrder()
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
    }

    @Test
    fun `runFlow whose condition is false is skipped`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  visible: Cookies
                commands:
                  - tapOn: Accept
        """
        val look = AssertVisibleStep(element(text = "Cookies", timeoutMs = 0, stable = false))
        val device = FakeDevice(look to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")))

        val execution = execute(flow, device)

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("runFlow")
        assertThat(execution.steps.map { it.outcome }).containsExactly(Skipped)
        assertThat(device.steps).containsExactly(look)
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `a visible condition looks once`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  visible: Cookies
                commands:
                  - tapOn: Accept
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(
            AssertVisibleStep(element(text = "Cookies", timeoutMs = 0, stable = false)),
            TapOnStep(element(text = "Accept")),
        ).inOrder()
    }

    @Test
    fun `a visible condition with a timeout waits that long`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  visible:
                    text: Cookies
                    timeout: 2000
                commands:
                  - tapOn: Accept
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(
            AssertVisibleStep(element(text = "Cookies", timeoutMs = 2000, stable = false)),
            TapOnStep(element(text = "Accept")),
        ).inOrder()
    }

    /** Both branches: the element is gone and the commands execute, then it is still there and they do not. */
    @Test
    fun `a notVisible condition asks for absence`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  notVisible: Offer
                commands:
                  - tapOn: Continue
        """
        val look = AssertNotVisibleStep(selector(text = "Offer").absent(0))
        val gone = FakeDevice()
        val stillThere =
            FakeDevice(look to StepOutcome.Failed(ExpectationFailed(ELEMENT_STILL_VISIBLE, "the element is still visible")))

        execute(flow, gone)
        val skipped = execute(flow, stillThere)

        assertThat(gone.steps).containsExactly(look, TapOnStep(element(text = "Continue"))).inOrder()
        assertThat(stillThere.steps).containsExactly(look)
        assertThat(skipped.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("runFlow")
        assertThat(skipped.steps.map { it.outcome }).containsExactly(Skipped)
        assertThat(skipped.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `a notVisible condition with a timeout waits that long for absence`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  notVisible:
                    text: Offer
                    timeout: 2000
                commands:
                  - tapOn: Continue
        """
        val look = AssertNotVisibleStep(selector(text = "Offer").absent(2000))
        val gone = FakeDevice()
        val stillThere =
            FakeDevice(look to StepOutcome.Failed(ExpectationFailed(ELEMENT_STILL_VISIBLE, "the element is still visible")))

        execute(flow, gone)
        val skipped = execute(flow, stillThere)

        assertThat(gone.steps).containsExactly(look, TapOnStep(element(text = "Continue"))).inOrder()
        assertThat(stillThere.steps).containsExactly(look)
        assertThat(skipped.steps.map { it.outcome }).containsExactly(Skipped)
        assertThat(skipped.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `a true condition takes a boolean`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  true: ${'$'}{1 > 0}
                commands:
                  - tapOn: A
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
        val names = execution.events.filterIsInstance<StepStarted>().map { it.name }
        assertThat(names).containsExactly("runFlow", "tapOn").inOrder()
        assertThat(execution.steps.map { it.outcome }).containsExactly(Passed, Passed).inOrder()
    }

    @Test
    fun `a true condition fails on undefined`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  true: ${'$'}{output.count}
                commands:
                  - tapOn: A
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("runFlow")
        assertThat(execution.steps.map { it.outcome to it.failureCode }).containsExactly(Failed to VALUE_INVALID)
        assertThat(execution.failure).isInstanceOf(FlowInvalid::class.java)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(device.steps).isEmpty()
    }

    @Test
    fun `a condition is not a step`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  visible: Cookies
                commands:
                  - tapOn: Accept
        """
        val look = AssertVisibleStep(element(text = "Cookies", timeoutMs = 0, stable = false))
        val device = FakeDevice(look to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")))

        val execution = execute(flow, device)

        // The device was asked, and the only step is the command the condition belongs to.
        assertThat(device.steps).containsExactly(look)
        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.commandId }).containsExactly("/commands/0")
        assertThat(execution.events.filterIsInstance<StepFinished>()).hasSize(1)
    }

    @Test
    fun `a condition asked of an unavailable device fails the command as DeviceUnavailable`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  visible: Cookies
                commands:
                  - tapOn: Accept
        """
        val look = AssertVisibleStep(element(text = "Cookies", timeoutMs = 0, stable = false))
        val gone = DeviceUnavailable(DEVICE_UNAVAILABLE, "the device is gone")
        val device = FakeDevice(look to StepOutcome.Failed(gone))

        val execution = execute(flow, device)

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("runFlow")
        val outcomes = execution.events.filterIsInstance<StepFinished>().map { it.outcome }
        assertThat(outcomes).containsExactly(StepOutcome.Failed(gone))
        assertThat(device.steps).containsExactly(look)
        assertThat(execution.failure).isEqualTo(gone)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
    }

    @Test
    fun `a condition whose look cannot read the screen is false`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  visible: Cookies
                commands:
                  - tapOn: Accept
        """
        val look = AssertVisibleStep(element(text = "Cookies", timeoutMs = 0, stable = false))
        val device =
            FakeDevice(look to StepOutcome.Failed(ExpectationFailed(SCREEN_UNREADABLE, "the screen could not be read")))

        val execution = execute(flow, device)

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("runFlow")
        assertThat(execution.steps.map { it.outcome }).containsExactly(Skipped)
        assertThat(device.steps).containsExactly(look)
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    /** Both hold and the commands execute; then each in turn does not, and they do not. The looks stop at the first that fails. */
    @Test
    fun `a condition with two keys holds only when both hold`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  visible: Cookies
                  notVisible: Offer
                commands:
                  - tapOn: Accept
        """
        val cookies = AssertVisibleStep(element(text = "Cookies", timeoutMs = 0, stable = false))
        val offer = AssertNotVisibleStep(selector(text = "Offer").absent(0))
        val bothHold = FakeDevice()
        val offerStillThere =
            FakeDevice(offer to StepOutcome.Failed(ExpectationFailed(ELEMENT_STILL_VISIBLE, "the element is still visible")))
        val noCookies =
            FakeDevice(cookies to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")))

        val executed = execute(flow, bothHold)
        val skippedForTheSecond = execute(flow, offerStillThere)
        val skippedForTheFirst = execute(flow, noCookies)

        assertThat(bothHold.steps).containsExactly(cookies, offer, TapOnStep(element(text = "Accept"))).inOrder()
        assertThat(executed.steps.map { it.outcome }).containsExactly(Passed, Passed).inOrder()
        assertThat(offerStillThere.steps).containsExactly(cookies, offer).inOrder()
        assertThat(skippedForTheSecond.steps.map { it.outcome }).containsExactly(Skipped)
        assertThat(noCookies.steps).containsExactly(cookies)
        assertThat(skippedForTheFirst.steps.map { it.outcome }).containsExactly(Skipped)
    }

    @Test
    fun `a condition whose true key is false does not look at the device`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  visible: Cookies
                  true: ${'$'}{1 > 2}
                commands:
                  - tapOn: Accept
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(execution.steps.map { it.outcome }).containsExactly(Skipped)
        assertThat(device.steps).isEmpty()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `env adds no step and shifts no command id`() {
        val withEnv = """
            appId: com.example
            env:
              X: a
            ---
            - runFlow:
                env:
                  Y: b
                commands:
                  - tapOn: A
            - tapOn: B
        """
        val withoutEnv = """
            appId: com.example
            ---
            - runFlow:
                commands:
                  - tapOn: A
            - tapOn: B
        """

        val idsWithEnv = execute(withEnv).events.filterIsInstance<StepStarted>().map { it.commandId }
        val idsWithoutEnv = execute(withoutEnv).events.filterIsInstance<StepStarted>().map { it.commandId }

        assertThat(idsWithEnv).containsExactly("/commands/0", "/commands/0/subcommands/0", "/commands/1").inOrder()
        assertThat(idsWithoutEnv).isEqualTo(idsWithEnv)
    }

    @Test
    fun `runFlow env is visible inside and gone after`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                env:
                  X: in
                commands:
                  - inputText: ${'$'}{X}
            - inputText: ${'$'}{X || "gone"}
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(InputTextStep("in"), InputTextStep("gone")).inOrder()
    }

    @Test
    fun `a subflow's own env is applied on top of runFlow's env`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                file: sub.yaml
                env:
                  X: outer
                  Y: y
        """
        val sub = """
            env:
              X: sub ${'$'}{Y}
            ---
            - inputText: ${'$'}{X}
        """
        val device = FakeDevice()

        execute(flow, device, files = mapOf("sub.yaml" to sub))

        assertThat(device.steps).containsExactly(InputTextStep("sub y"))
    }

    @Test
    fun `a value in runFlow's env can read one written before it`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                env:
                  WHO: world
                  GREETING: hello ${'$'}{WHO}
                commands:
                  - inputText: ${'$'}{GREETING}
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(InputTextStep("hello world"))
    }

    @Test
    fun `a value in a subflow's env that cannot be evaluated fails the runFlow step and nothing of the subflow executes`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
            - tapOn: After
        """
        val sub = """
            env:
              GREETING: ${'$'}{missing.name}
            onFlowStart:
              - tapOn: S
            onFlowComplete:
              - tapOn: C
            ---
            - inputText: ${'$'}{GREETING}
        """
        val device = FakeDevice()

        val execution = execute(flow, device, files = mapOf("sub.yaml" to sub))

        assertThat(execution.steps).containsExactly(StepSummary("runFlow sub.yaml", Failed, SCRIPT_THREW))
        assertThat(device.steps).isEmpty()
        assertThat(execution.failure).isInstanceOf(ScriptFailed::class.java)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `a failed step in a subflow fails the runFlow step with the child's failure`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
            - tapOn: After
        """
        val notFound = ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")
        val device = FakeDevice(TapOnStep(element(text = "A")) to StepOutcome.Failed(notFound))

        val execution = execute(flow, device, files = mapOf("sub.yaml" to "- tapOn: A"))

        assertThat(execution.steps).containsExactly(
            StepSummary("runFlow sub.yaml", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND),
        ).inOrder()
        assertThat(execution.events.filterIsInstance<StepFinished>().map { it.failure }).containsExactly(notFound, notFound)
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
        assertThat(execution.failure).isEqualTo(notFound)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `a subflow used twice gives two sets of command ids`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
            - runFlow: sub.yaml
        """

        val execution = execute(flow, files = mapOf("sub.yaml" to "- tapOn: A"))

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.commandId }).containsExactly(
            "/commands/0",
            "/commands/0/subflow/commands/0",
            "/commands/1",
            "/commands/1/subflow/commands/0",
        ).inOrder()
    }

    @Test
    fun `a subflow's own appId does not change the app under test`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
        """
        val sub = """
            appId: com.sub
            ---
            - launchApp
        """
        val device = FakeDevice()

        execute(flow, device, files = mapOf("sub.yaml" to sub))

        assertThat(device.steps).containsExactly(LaunchAppStep(AppId("com.example")))
    }

    @Test
    fun `optional on runFlow absorbs an expectation failure inside it`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                file: sub.yaml
                optional: true
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device, files = mapOf("sub.yaml" to "- tapOn: A"))

        assertThat(execution.steps).containsExactly(
            StepSummary("runFlow sub.yaml", Warned, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND),
        ).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    /** A crash is not the answer "not visible" either: it is the command's failure, and the flow's. */
    @Test
    fun `a condition whose look finds the app crashed fails the command as AppCrashed`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  visible: Cookies
                commands:
                  - tapOn: Accept
        """
        val look = AssertVisibleStep(element(text = "Cookies", timeoutMs = 0, stable = false))
        val crashed = AppCrashed(APP_CRASHED, "the app crashed")
        val device = FakeDevice(look to StepOutcome.Failed(crashed))

        val execution = execute(flow, device)

        val outcomes = execution.events.filterIsInstance<StepFinished>().map { it.outcome }
        assertThat(outcomes).containsExactly(StepOutcome.Failed(crashed))
        assertThat(device.steps).containsExactly(look)
        assertThat(execution.failure).isEqualTo(crashed)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `a runFlow with an empty list of commands passes, with no step under it`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                commands: []
        """

        val execution = execute(flow)

        assertThat(execution.steps).containsExactly(StepSummary("runFlow (inline)", Passed))
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }
}
