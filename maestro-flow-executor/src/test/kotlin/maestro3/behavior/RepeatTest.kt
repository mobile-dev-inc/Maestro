package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FailureCodes.CANCELLED
import maestro.flowexecutor.contract.FailureCodes.DEVICE_UNAVAILABLE
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.Ended.Failed
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.behavior.Ended.Skipped
import maestro.flowexecutor.maestro3.behavior.Ended.Warned
import maestro.flowexecutor.maestro3.commands.AssertVisibleStep
import maestro.flowexecutor.maestro3.commands.InputTextStep
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/** `repeat`: how many passes its body gets, when the loop ends, and what its step reports. */
class RepeatTest {

    @Test
    fun `repeat times executes the body that many times, one step per pass`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                times: 3
                commands:
                  - tapOn: Next
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("repeat 3 times", Passed),
            StepSummary("""tapOn "Next"""", Passed),
            StepSummary("""tapOn "Next"""", Passed),
            StepSummary("""tapOn "Next"""", Passed),
        ).inOrder()
        val started = execution.events.filterIsInstance<StepStarted>()
        val repeat = started.first()
        assertThat(repeat.commandId).isEqualTo("/commands/0")
        assertThat(started.drop(1).map { it.commandId }).containsExactly(
            "/commands/0/subcommands/0",
            "/commands/0/subcommands/0",
            "/commands/0/subcommands/0",
        )
        assertThat(started.drop(1).map { it.parentStepId }).containsExactly(repeat.stepId, repeat.stepId, repeat.stepId)
        assertThat(device.steps).containsExactly(
            TapOnStep(element(text = "Next")),
            TapOnStep(element(text = "Next")),
            TapOnStep(element(text = "Next")),
        )
    }

    @Test
    fun `repeat while stops when the condition turns false`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                while:
                  visible: More
                commands:
                  - tapOn: More
        """
        val look = AssertVisibleStep(element(text = "More", timeoutMs = 0, stable = false))
        val tap = TapOnStep(element(text = "More"))
        val looks = AtomicInteger()
        val device = FakeDevice { step ->
            if (step == look && looks.incrementAndGet() > 2) {
                StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched"))
            } else {
                StepOutcome.Passed
            }
        }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("repeat while", Passed),
            StepSummary("""tapOn "More"""", Passed),
            StepSummary("""tapOn "More"""", Passed),
        ).inOrder()
        assertThat(device.steps).containsExactly(look, tap, look, tap, look).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `times and while together end the loop at whichever comes first`() {
        val conditionEndsIt = """
            appId: com.example
            ---
            - repeat:
                times: 5
                while:
                  visible: More
                commands:
                  - tapOn: More
        """
        val countEndsIt = """
            appId: com.example
            ---
            - repeat:
                times: 1
                while:
                  visible: More
                commands:
                  - tapOn: More
        """
        val look = AssertVisibleStep(element(text = "More", timeoutMs = 0, stable = false))
        val tap = TapOnStep(element(text = "More"))

        // A device on which the look passes twice, then finds nothing.
        fun moreShownTwice(): FakeDevice {
            val looks = AtomicInteger()
            return FakeDevice { step ->
                if (step == look && looks.incrementAndGet() > 2) {
                    StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched"))
                } else {
                    StepOutcome.Passed
                }
            }
        }
        val firstDevice = moreShownTwice()
        val secondDevice = moreShownTwice()

        val endedByCondition = execute(conditionEndsIt, firstDevice)
        val endedByCount = execute(countEndsIt, secondDevice)

        assertThat(firstDevice.steps.filter { it == tap }).hasSize(2)
        val namesEndedByCondition = endedByCondition.events.filterIsInstance<StepStarted>().map { it.name }
        assertThat(namesEndedByCondition).containsExactly("repeat", "tapOn", "tapOn").inOrder()
        assertThat(endedByCondition.steps.map { it.outcome }).containsExactly(Passed, Passed, Passed)
        assertThat(secondDevice.steps.filter { it == tap }).hasSize(1)
        val namesEndedByCount = endedByCount.events.filterIsInstance<StepStarted>().map { it.name }
        assertThat(namesEndedByCount).containsExactly("repeat", "tapOn").inOrder()
        assertThat(endedByCount.steps.map { it.outcome }).containsExactly(Passed, Passed)
    }

    @Test
    fun `a failure inside repeat fails the repeat step and stops`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                times: 3
                commands:
                  - tapOn: Next
        """
        val notFound = ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")
        val device = FakeDevice(TapOnStep(element(text = "Next")) to StepOutcome.Failed(notFound))

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("repeat 3 times", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "Next"""", Failed, ELEMENT_NOT_FOUND),
        ).inOrder()
        assertThat(execution.events.filterIsInstance<StepFinished>().map { it.failure }).containsExactly(notFound, notFound)
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "Next")))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `times is evaluated once on entry`() {
        val flow = """
            appId: com.example
            ---
            - runScript: start.js
            - repeat:
                times: ${'$'}{output.n}
                commands:
                  - runScript: inc.js
            - inputText: ${'$'}{output.n}
        """
        val files = mapOf(
            "start.js" to "output.n = 2",
            "inc.js" to "output.n = output.n + 5",
        )
        val device = FakeDevice()

        val execution = execute(flow, device, files)

        // Two passes, though the body had made `output.n` 7 by the end of the first.
        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.commandId }).containsExactly(
            "/commands/0",
            "/commands/1",
            "/commands/1/subcommands/0",
            "/commands/1/subcommands/0",
            "/commands/2",
        ).inOrder()
        assertThat(device.steps).containsExactly(InputTextStep("12"))
    }

    @Test
    fun `repeat zero times is skipped and executes nothing`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                times: 0
                commands:
                  - tapOn: Next
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("repeat")
        assertThat(execution.steps.map { it.outcome }).containsExactly(Skipped)
        assertThat(device.steps).isEmpty()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    /** The look finds nothing the first time it is asked, so no pass is made. A command after the `repeat` still executes. */
    @Test
    fun `a repeat whose while condition does not hold at once is skipped, with no step under it`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                while:
                  visible: More
                commands:
                  - tapOn: More
            - tapOn: Done
        """
        val look = AssertVisibleStep(element(text = "More", timeoutMs = 0, stable = false))
        val device = FakeDevice(look to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")))

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("repeat while", Skipped),
            StepSummary("""tapOn "Done"""", Passed),
        ).inOrder()
        assertThat(device.steps).containsExactly(look, TapOnStep(element(text = "Done"))).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    /** The count and the condition are both scripts whose values are easy to find in a sentence that repeated them. */
    @Test
    fun `the reason a repeat was skipped is one sentence, with no evaluated value in it`() {
        val byCount = """
            appId: com.example
            ---
            - repeat:
                times: ${'$'}{7777 - 7777}
                commands:
                  - tapOn: Next
        """
        val byCondition = """
            appId: com.example
            ---
            - repeat:
                times: 7777
                while:
                  true: ${'$'}{"secret-7777" === ""}
                commands:
                  - tapOn: Next
        """

        val reasons = listOf(byCount, byCondition).map { flow ->
            val finished = execute(flow).events.filterIsInstance<StepFinished>().single()
            (finished.outcome as StepOutcome.Skipped).reason
        }

        assertThat(reasons.toSet()).hasSize(1)
        assertThat(reasons.first()).contains("no pass")
        assertThat(reasons.first()).doesNotContain("7777")
    }

    /** The condition's script counts how often it is asked, in `output`. Asked once, it would stay true for all five passes. */
    @Test
    fun `a while condition is evaluated again before every pass`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                times: 5
                while:
                  true: ${'$'}{(output.asked = (output.asked || 0) + 1) <= 2}
                commands:
                  - tapOn: Next
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(device.steps).containsExactly(TapOnStep(element(text = "Next")), TapOnStep(element(text = "Next")))
        assertThat(execution.steps.map { it.outcome }).containsExactly(Passed, Passed, Passed)
    }

    /** The condition is asked before each of the two passes, and not again once the count is reached. */
    @Test
    fun `what a while condition prints arrives on the repeat step's consoleOutput`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                times: 2
                while:
                  true: ${'$'}{console.log("asking"), true}
                commands:
                  - tapOn: Next
        """

        val execution = execute(flow)

        val repeat = execution.events.filterIsInstance<StepStarted>().first { it.name == "repeat" }
        val finished = execution.events.filterIsInstance<StepFinished>().first { it.stepId == repeat.stepId }
        assertThat(finished.consoleOutput).containsExactly("asking", "asking")
    }

    @Test
    fun `optional on repeat absorbs an expectation failure inside it`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                times: 3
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
            StepSummary("repeat 3 times", Warned, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "Next"""", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "After"""", Passed),
        ).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
    }

    /** The condition is a script that gives true the first time it is asked and throws the second. */
    @Test
    fun `a while condition that cannot be evaluated on a later pass fails the repeat there`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                while:
                  true: '${'$'}{output.asked = (output.asked || 0) + 1, output.asked < 2 ? true : null.x}'
                commands:
                  - tapOn: Next
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("repeat while", Failed, SCRIPT_THREW),
            StepSummary("""tapOn "Next"""", Passed),
        ).inOrder()
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "Next")))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    /** The device is there for the first look and gone for the second. A device that is gone does not mean "not visible". */
    @Test
    fun `a while look that could not tell on a later pass fails the repeat there`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                while:
                  visible: Next
                commands:
                  - tapOn: Next
        """
        val look = AssertVisibleStep(element(text = "Next", timeoutMs = 0, stable = false))
        val gone = DeviceUnavailable(DEVICE_UNAVAILABLE, "the device is gone")
        val looks = AtomicInteger()
        val device = FakeDevice { step ->
            if (step == look && looks.incrementAndGet() == 2) StepOutcome.Failed(gone) else StepOutcome.Passed
        }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("repeat while", Failed, DEVICE_UNAVAILABLE),
            StepSummary("""tapOn "Next"""", Passed),
        ).inOrder()
        assertThat(execution.failure).isEqualTo(gone)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
    }

    /** Nothing in the flow ends this loop. The cancel lands in its third pass, and the loop ends there. */
    @Test
    fun `a cancel ends a repeat whose condition never turns false`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                while:
                  true: ${'$'}{true}
                commands:
                  - inputText: ${'$'}{"a"}
        """
        val cancel = Cancel()
        val typed = AtomicInteger()
        val device = FakeDevice {
            if (typed.incrementAndGet() == 3) cancel.now()
            StepOutcome.Passed
        }

        val execution = execute(flow, device, cancel = cancel)

        assertThat(device.steps).hasSize(3)
        assertThat(execution.steps.first()).isEqualTo(StepSummary("repeat while", Failed, CANCELLED))
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.rethrewCancellation).isTrue()
    }
}
