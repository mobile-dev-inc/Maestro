package maestro.flowexecutor.maestro3.behavior

import com.fasterxml.jackson.databind.ObjectMapper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import maestro.flowexecutor.conformance.RecordingFlowListener
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.CommandIds
import maestro.flowexecutor.contract.CommandIds.FlowList
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FailureCodes.CANCELLED
import maestro.flowexecutor.contract.FailureCodes.DEVICE_UNAVAILABLE
import maestro.flowexecutor.contract.FailureCodes.FLOW_INVALID
import maestro.flowexecutor.contract.FailureCodes.INTERNAL_ERROR
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.contract.FlowEvent
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.InternalError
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
import maestro.flowexecutor.maestro3.commands.Maestro3DiagnosticCodes.COMMAND_UNKNOWN
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.Scripts
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import maestro.flowexecutor.maestro3.executor.ExecutionPorts
import maestro.flowexecutor.maestro3.executor.stepTraceListener
import maestro.flowexecutor.maestro3.interpreter.ArtifactSink
import maestro.flowexecutor.maestro3.interpreter.ArtifactWrite
import maestro.flowexecutor.maestro3.interpreter.Bounds
import maestro.flowexecutor.maestro3.interpreter.Caps
import maestro.flowexecutor.maestro3.interpreter.Clock
import maestro.flowexecutor.maestro3.interpreter.ElementEvidence
import maestro.flowexecutor.maestro3.interpreter.Point
import maestro.flowexecutor.maestro3.interpreter.ScreenCapture
import maestro.flowexecutor.maestro3.interpreter.StepEvidence
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The listeners the executor ships (evidence capture, the Maestro log, the step trace) and the rules it
 * follows when it calls a caller's listener.
 */
class ListenersTest {

    /**
     * The first listener cancels the execution while it handles `StepStarted`. The one after it suspends before
     * it notes the event, which a cancelled coroutine cannot do unless the call is kept from the cancel.
     */
    @Test
    fun `an event reaches the listeners after one that cancels the execution`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val heard = CopyOnWriteArrayList<String>()
        val after = object : FlowListener {
            override suspend fun onStepStarted(event: StepStarted) {
                yield()
                heard += event.description
            }
        }

        val execution = execute(flow, listeners = listOf(after), cancelAt = { it is StepStarted })

        assertThat(heard).containsExactly("""tapOn "A"""")
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.rethrewCancellation).isTrue()
    }

    @Test
    fun `a failed step gets a screenshot and a hierarchy`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.outputFiles).containsAtLeast("screenshots/step-000.png", "screen-hierarchy/step-000.json")
        assertThat(execution.events.filter { it is ArtifactWritten && it.stepId != null }).containsExactly(
            ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREENSHOT, "screenshots/step-000.png"),
            ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREEN_HIERARCHY, "screen-hierarchy/step-000.json"),
        )
    }

    @Test
    fun `a warned step gets a screenshot`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                optional: true
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Warned, ELEMENT_NOT_FOUND))
        assertThat(execution.outputFiles).contains("screenshots/step-000.png")
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.SCREENSHOT })
            .containsExactly(ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREENSHOT, "screenshots/step-000.png"))
    }

    /** One of each kind of step that can be around another: a `repeat`, a `retry` and a `runFlow`. */
    @Test
    fun `the steps around a failed step get their own`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                times: 1
                commands:
                  - retry:
                      maxRetries: 0
                      commands:
                        - runFlow:
                            commands:
                              - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.stepId to it.name })
            .containsExactly(0 to "repeat", 1 to "retry", 2 to "runFlow", 3 to "tapOn").inOrder()
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.SCREENSHOT }).containsExactly(
            ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREENSHOT, "screenshots/step-000.png"),
            ArtifactWritten("flow.yaml", 1, ArtifactKind.SCREENSHOT, "screenshots/step-001.png"),
            ArtifactWritten("flow.yaml", 2, ArtifactKind.SCREENSHOT, "screenshots/step-002.png"),
            ArtifactWritten("flow.yaml", 3, ArtifactKind.SCREENSHOT, "screenshots/step-003.png"),
        )
        assertThat(execution.outputFiles).containsAtLeast(
            "screenshots/step-000.png",
            "screenshots/step-001.png",
            "screenshots/step-002.png",
            "screenshots/step-003.png",
        )
    }

    /** Stopping what the flow left open can change the screen, a recording's overlay for one, so the capture comes first. */
    @Test
    fun `a failed step's screen is captured before anything is stopped`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        execute(flow, device)

        assertThat(device.calls).containsExactly("perform", "captureScreen", "stopOpen", "crash").inOrder()
    }

    @Test
    fun `a cancelled step gets none`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val cancel = Cancel()
        val device = FakeDevice {
            cancel.now()
            awaitCancellation()
        }

        val execution = execute(flow, device, cancel = cancel)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, CANCELLED))
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.SCREENSHOT }).isEmpty()
        assertThat(device.captures).isEqualTo(0)
    }

    @Test
    fun `no capture is tried when the device is unavailable`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(DeviceUnavailable(DEVICE_UNAVAILABLE, "the device is gone")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, DEVICE_UNAVAILABLE))
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(device.captures).isEqualTo(0)
    }

    @Test
    fun `a capture that fails leaves the outcome reported and nothing listed`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        device.screen = { ScreenCapture(null, null) }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND))
        assertThat(execution.failure).isEqualTo(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched"))
        assertThat(device.captures).isEqualTo(1)
        assertThat(execution.manifest).isNotNull()
        val evidenceKinds = listOf(ArtifactKind.SCREENSHOT, ArtifactKind.SCREEN_HIERARCHY)
        assertThat(execution.manifest?.entries?.filter { it.kind in evidenceKinds }).isEmpty()
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind in evidenceKinds }).isEmpty()
    }

    @Test
    fun `a capture with a screenshot and no hierarchy keeps the screenshot`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        device.screen = { ScreenCapture(PNG_1X1, null) }

        val execution = execute(flow, device)

        val evidenceKinds = listOf(ArtifactKind.SCREENSHOT, ArtifactKind.SCREEN_HIERARCHY)
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind in evidenceKinds })
            .containsExactly(ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREENSHOT, "screenshots/step-000.png"))
    }

    @Test
    fun `a capture with a hierarchy and no screenshot keeps the hierarchy`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        device.screen = { ScreenCapture(null, "{}") }

        val execution = execute(flow, device)

        val evidenceKinds = listOf(ArtifactKind.SCREENSHOT, ArtifactKind.SCREEN_HIERARCHY)
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind in evidenceKinds })
            .containsExactly(ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREEN_HIERARCHY, "screen-hierarchy/step-000.json"))
    }

    @Test
    fun `a capture that hangs is cut off`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        device.screen = { awaitCancellation() }

        val execution = execute(flow, device, caps = Caps(captureMs = 200))

        assertThat(device.captures).isEqualTo(1)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(execution.failure).isEqualTo(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched"))
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.SCREENSHOT }).isEmpty()
    }

    /**
     * The second flow is the other half of the rule: the `runFlow` step around the failed script does touch
     * the device, so it gets a screenshot of its own, and the `runScript` step inside it still gets none.
     */
    @Test
    fun `a failed runScript step gets no screenshot`() {
        val flow = """
            appId: com.example
            ---
            - runScript: bad.js
        """
        val insideRunFlow = """
            appId: com.example
            ---
            - runFlow:
                commands:
                  - runScript: bad.js
        """
        val files = mapOf("bad.js" to """throw new Error("no")""")
        val device = FakeDevice()
        val deviceOfRunFlow = FakeDevice()

        val execution = execute(flow, device, files = files)
        val aroundIt = execute(insideRunFlow, deviceOfRunFlow, files = files)

        assertThat(execution.steps).containsExactly(StepSummary("runScript bad.js", Failed, SCRIPT_THREW))
        assertThat(device.captures).isEqualTo(0)
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.SCREENSHOT }).isEmpty()
        assertThat(aroundIt.steps).containsExactly(
            StepSummary("runFlow (inline)", Failed, SCRIPT_THREW),
            StepSummary("runScript bad.js", Failed, SCRIPT_THREW),
        ).inOrder()
        assertThat(aroundIt.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.SCREENSHOT })
            .containsExactly(ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREENSHOT, "screenshots/step-000.png"))
        assertThat(deviceOfRunFlow.captures).isEqualTo(1)
    }

    /**
     * "Before" is held by the order the device was asked in, not by the file's name. What is captured before a
     * step, and at the end, is a screenshot and no hierarchy: the device is asked for the screenshot alone, so
     * it reads no hierarchy that nothing would keep.
     */
    @Test
    fun `screenshotEveryStep captures before every step and at the end`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn: B
        """
        val device = FakeDevice()

        val execution = execute(flow, device, options = { it.copy(screenshotEveryStep = true) })

        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(device.calls.filter { it == "perform" || it.startsWith("capture") })
            .containsExactly("captureScreenshot", "perform", "captureScreenshot", "perform", "captureScreenshot").inOrder()
        assertThat(execution.outputFiles)
            .containsAtLeast("screenshots/step-000-before.png", "screenshots/step-001-before.png", "screenshots/final.png")
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.SCREENSHOT }).containsExactly(
            ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREENSHOT, "screenshots/step-000-before.png"),
            ArtifactWritten("flow.yaml", 1, ArtifactKind.SCREENSHOT, "screenshots/step-001-before.png"),
            ArtifactWritten("flow.yaml", null, ArtifactKind.SCREENSHOT, "screenshots/final.png"),
        ).inOrder()
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.SCREEN_HIERARCHY }).isEmpty()
    }

    /**
     * Evidence capture hears `StepStarted` first and writes a file while it handles it. The caller still hears
     * of the step before it hears of the step's file, and of the failure before the failure's files. Which of
     * the failure's two files is announced first is not held.
     */
    @Test
    fun `a file evidence capture writes for an event is announced after that event`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device, options = { it.copy(screenshotEveryStep = true) })

        val heard = execution.events.mapNotNull { event ->
            when (event) {
                is StepStarted -> "StepStarted"
                is StepFinished -> "StepFinished"
                is ArtifactWritten -> event.relativePath.takeIf { event.stepId != null }
                is FlowStarted, is FlowFinished -> null
            }
        }
        assertThat(heard.take(3)).containsExactly("StepStarted", "screenshots/step-000-before.png", "StepFinished").inOrder()
        assertThat(heard.drop(3)).containsExactly("screenshots/step-000.png", "screen-hierarchy/step-000.json")
    }

    /** The option adds to what a failed step gets and takes nothing away: the step has both screenshots. */
    @Test
    fun `with screenshotEveryStep a failed step has its screenshot from before and the one of its failure`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device, options = { it.copy(screenshotEveryStep = true) })

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND))
        assertThat(device.calls.filter { it == "perform" || it.startsWith("capture") })
            .containsExactly("captureScreenshot", "perform", "captureScreen", "captureScreenshot").inOrder()
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.SCREENSHOT }).containsExactly(
            ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREENSHOT, "screenshots/step-000-before.png"),
            ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREENSHOT, "screenshots/step-000.png"),
            ArtifactWritten("flow.yaml", null, ArtifactKind.SCREENSHOT, "screenshots/final.png"),
        ).inOrder()
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.SCREEN_HIERARCHY })
            .containsExactly(ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREEN_HIERARCHY, "screen-hierarchy/step-000.json"))
    }

    /** The log is complete when it is written, so the screenshot at the end is written, and announced, before it. */
    @Test
    fun `with screenshotEveryStep the screenshot at the end is announced before the Maestro log`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """

        val execution = execute(flow, options = { it.copy(screenshotEveryStep = true) })

        assertThat(execution.events.filterIsInstance<ArtifactWritten>().map { it.relativePath })
            .containsExactly("screenshots/step-000-before.png", "screenshots/final.png", "logs/maestro.log").inOrder()
    }

    /** The cancel lands between two steps, so no step ends as cancelled: only the execution knows. */
    @Test
    fun `with screenshotEveryStep a cancelled flow gets no screenshot at the end`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn: B
        """
        val device = FakeDevice()

        val everyStep = { options: FlowOptions -> options.copy(screenshotEveryStep = true) }
        val execution = execute(flow, device, options = everyStep, cancelAt = { it is StepFinished })

        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(device.calls.filter { it == "perform" || it.startsWith("capture") })
            .containsExactly("captureScreenshot", "perform").inOrder()
        assertThat(execution.outputFiles).doesNotContain("screenshots/final.png")
    }

    /**
     * The cancel lands while the device is asked for the screen the flow left, after the last step and after
     * everything was stopped. It is a cancel like one anywhere else, and the screenshot was not taken. The cap on
     * a capture is longer than the harness waits, so only the cancel can end the call.
     */
    @Test
    fun `a cancel during the screenshot at the end ends the execution cancelled, with no screenshot at the end`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val cancel = Cancel()
        val device = FakeDevice()
        device.screen = {
            if (device.captures == 2) {
                cancel.now()
                awaitCancellation()
            }
            ScreenCapture(PNG_1X1, "{}")
        }

        val everyStep = { options: FlowOptions -> options.copy(screenshotEveryStep = true) }
        val caps = Caps(captureMs = LONGER_THAN_THE_HARNESS_WAITS_MS)
        val execution = execute(flow, device, options = everyStep, caps = caps, cancel = cancel)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(device.captures).isEqualTo(2)
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.outputFiles).doesNotContain("screenshots/final.png")
        val announced = execution.events.filterIsInstance<ArtifactWritten>().map { it.relativePath }
        assertThat(announced).doesNotContain("screenshots/final.png")
    }

    /**
     * The device never answers, and the cap on a capture is longer than the harness waits: only the cancel can
     * end the call. The failed step had ended before the cancel, so it keeps its failure. The step around it
     * was open, so it ends as cancelled and gets no capture of its own. The capture that was stopped is not a
     * listener that threw: the log has no line for one.
     */
    @Test
    fun `a cancel while a failed step's screen is captured stops the capture, and nothing is kept of it`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                commands:
                  - tapOn: A
        """
        val cancel = Cancel()
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        device.screen = {
            cancel.now()
            awaitCancellation()
        }

        val reading = ReadingTheLog()

        val caps = Caps(captureMs = LONGER_THAN_THE_HARNESS_WAITS_MS)
        val execution =
            execute(flow, device, options = reading.options, listeners = listOf(reading), caps = caps, cancel = cancel)

        assertThat(execution.steps).containsExactly(
            StepSummary("runFlow (inline)", Failed, CANCELLED),
            StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND),
        ).inOrder()
        assertThat(device.captures).isEqualTo(1)
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.rethrewCancellation).isTrue()
        val evidenceKinds = listOf(ArtifactKind.SCREENSHOT, ArtifactKind.SCREEN_HIERARCHY)
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind in evidenceKinds }).isEmpty()
        assertThat(reading.lines.filter { it.contains("finished", ignoreCase = true) }).hasSize(2)
        assertThat(reading.lines.filter { it.contains("listener", ignoreCase = true) }).isEmpty()
    }

    /**
     * As the case before this one, for the screenshot from before a step: the step is open, so it ends as cancelled.
     * The device is not asked to do the step: the cancel came before it was.
     */
    @Test
    fun `a cancel while the screen before a step is captured stops the capture, and the step ends cancelled`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val cancel = Cancel()
        val device = FakeDevice()
        device.screen = {
            cancel.now()
            awaitCancellation()
        }

        val everyStep = { options: FlowOptions -> options.copy(screenshotEveryStep = true) }
        val caps = Caps(captureMs = LONGER_THAN_THE_HARNESS_WAITS_MS)
        val execution = execute(flow, device, options = everyStep, caps = caps, cancel = cancel)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, CANCELLED))
        assertThat(device.captures).isEqualTo(1)
        assertThat(device.calls.filter { it == "perform" }).isEmpty()
        assertThat(device.steps).isEmpty()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.SCREENSHOT }).isEmpty()
    }

    /**
     * The device does not stop for the cancel: it answers all the same, with a screenshot and a hierarchy, as a
     * call that never looks for a cancel does. What it gives after the cancel is not kept.
     */
    @Test
    fun `a failed step's screen that the device gives after a cancel is not kept`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val cancel = Cancel()
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        device.screen = {
            cancel.now()
            ScreenCapture(PNG_1X1, "{}")
        }

        val execution = execute(flow, device, cancel = cancel)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND))
        assertThat(device.captures).isEqualTo(1)
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.rethrewCancellation).isTrue()
        val evidenceKinds = listOf(ArtifactKind.SCREENSHOT, ArtifactKind.SCREEN_HIERARCHY)
        assertThat(execution.outputFiles).containsNoneOf("screenshots/step-000.png", "screen-hierarchy/step-000.json")
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind in evidenceKinds }).isEmpty()
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.manifest?.entries?.filter { it.kind in evidenceKinds }).isEmpty()
    }

    /** As the case before this one, for the screenshot at the end: the second capture is the one at the end. */
    @Test
    fun `a screenshot at the end that the device gives after a cancel is not kept`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val cancel = Cancel()
        val device = FakeDevice()
        device.screen = {
            if (device.captures == 2) cancel.now()
            ScreenCapture(PNG_1X1, "{}")
        }

        val execution = execute(flow, device, options = { it.copy(screenshotEveryStep = true) }, cancel = cancel)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(device.captures).isEqualTo(2)
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.outputFiles).doesNotContain("screenshots/final.png")
        val announced = execution.events.filterIsInstance<ArtifactWritten>().map { it.relativePath }
        assertThat(announced).containsExactly("screenshots/step-000-before.png", "logs/maestro.log")
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.manifest?.entries?.filter { it.kind == ArtifactKind.SCREENSHOT }?.sumOf { it.count ?: 1 }).isEqualTo(1)
    }

    /**
     * The screenshot at the end is evidence, as a step's files are: the flow did not need it, so the verdict is
     * what the flow earned. The line has the type of what was thrown and not its message. The bundle's other
     * files do not depend on this one: the log and the manifest are written all the same.
     */
    @Test
    fun `a screenshot at the end that cannot be written is logged and changes nothing, and the Maestro log is still written`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val reading = ReadingTheLog()
        val everyStep = { options: FlowOptions -> reading.options(options).copy(screenshotEveryStep = true) }

        val refusing = { ports: ExecutionPorts -> ports.copy(artifacts = RefusingTheFinalScreenshot(ports.artifacts)) }
        val execution = execute(flow, options = everyStep, listeners = listOf(reading), ports = refusing)

        assertThat(execution.returned).isNotNull()
        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.failure).isNull()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(execution.outputFiles).contains("logs/maestro.log")
        assertThat(execution.outputFiles).doesNotContain("screenshots/final.png")
        assertThat(execution.manifest?.entries?.map { it.relativePath }).contains("logs/maestro.log")
        val notKept = reading.lines.filter { it.contains("screenshot at the end", ignoreCase = true) }
        assertThat(notKept).hasSize(1)
        assertThat(notKept.single()).contains("IOException")
        assertThat(reading.lines.filter { it.contains("no space left") }).isEmpty()
    }

    /** As the case before this one, for a device that throws when it is asked for the screen the flow left. */
    @Test
    fun `a screenshot at the end that cannot be captured is logged and changes nothing`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice()
        device.screen = {
            if (device.captures == 2) throw IllegalStateException("the screen could not be read")
            ScreenCapture(PNG_1X1, "{}")
        }
        val reading = ReadingTheLog()
        val everyStep = { options: FlowOptions -> reading.options(options).copy(screenshotEveryStep = true) }

        val execution = execute(flow, device, options = everyStep, listeners = listOf(reading))

        assertThat(execution.returned).isNotNull()
        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(device.captures).isEqualTo(2)
        assertThat(execution.failure).isNull()
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(execution.outputFiles).doesNotContain("screenshots/final.png")
        val notKept = reading.lines.filter { it.contains("screenshot at the end", ignoreCase = true) }
        assertThat(notKept).hasSize(1)
        assertThat(notKept.single()).contains("IllegalStateException")
        assertThat(reading.lines.filter { it.contains("could not be read") }).isEmpty()
    }

    @Test
    fun `with screenshotEveryStep a flow that does not start asks nothing of the device`() {
        val notLoading = """
            appId: com.example
            ---
            - explode
        """
        val device = FakeDevice()

        val execution = execute(notLoading, device, options = { it.copy(screenshotEveryStep = true) })

        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(execution.events.filterIsInstance<FlowStarted>()).isEmpty()
        assertThat(device.calls).isEmpty()
    }

    /**
     * After the step that found the device gone, the hook still executes: its step gets no screenshot from
     * before, none for its own failure, which is not the device's, and there is none at the end.
     */
    @Test
    fun `once the device is unavailable nothing more is captured`() {
        val flow = """
            appId: com.example
            onFlowComplete:
              - tapOn: B
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(DeviceUnavailable(DEVICE_UNAVAILABLE, "the device is gone")),
            TapOnStep(element(text = "B")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device, options = { it.copy(screenshotEveryStep = true) })

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "A"""", Failed, DEVICE_UNAVAILABLE),
            StepSummary("""tapOn "B"""", Failed, ELEMENT_NOT_FOUND),
        ).inOrder()
        assertThat(device.calls.filter { it == "perform" || it.startsWith("capture") })
            .containsExactly("captureScreenshot", "perform", "perform").inOrder()
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.SCREENSHOT })
            .containsExactly(ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREENSHOT, "screenshots/step-000-before.png"))
    }

    @Test
    fun `the Maestro log is always written`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val notLoading = """
            appId: com.example
            ---
            - explode
        """

        val execution = execute(flow)
        val notLoaded = execute(notLoading)

        listOf(execution, notLoaded).forEach { either ->
            assertThat(either.outputFiles).contains("logs/maestro.log")
            assertThat(either.manifest?.entries?.filter { it.kind == ArtifactKind.MAESTRO_LOG }?.map { it.relativePath })
                .containsExactly("logs/maestro.log")
        }
        assertThat(maestroLogOf(flow).filter { it.isNotBlank() }).isNotEmpty()
        assertThat(maestroLogOf(notLoading).filter { it.isNotBlank() }).isNotEmpty()
    }

    /**
     * The line has how many problems there are, and where each is with its code beside the place. A code is a
     * fixed word and never the flow's text. What each problem says is in the result's diagnostics and not in the
     * log: a problem's message can quote the flow, a script included.
     */
    @Test
    fun `the Maestro log of a flow that does not load says so, with how many problems, where they are and the code of each`() {
        val notLoading = """
            appId: com.example
            ---
            - explode
            - tapOn: A
            - implode
        """

        val log = maestroLogOf(notLoading)

        val notLoaded = log.filter { it.contains("does not load", ignoreCase = true) }
        assertThat(notLoaded).hasSize(1)
        assertThat(notLoaded.single()).contains("2 problems")
        assertThat(notLoaded.single()).contains("flow.yaml:3")
        assertThat(notLoaded.single()).contains("flow.yaml:5")
        assertThat(Regex(COMMAND_UNKNOWN).findAll(notLoaded.single()).count()).isEqualTo(2)
        assertThat(log.filter { it.contains("explode") || it.contains("implode") }).isEmpty()
    }

    /**
     * The last line of every log, whatever came before it: a flow that passed, failed, did not load or was
     * cancelled. It says how the flow ended and not how the execution did: the artifacts are finished after the
     * log is written, and the line stays true when that fails.
     */
    @Test
    fun `the Maestro log ends with how the flow ended, with the verdict and the failure's type and code`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val notLoading = """
            appId: com.example
            ---
            - explode
        """
        val failing = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        val cancel = Cancel()
        val cancelling = FakeDevice {
            cancel.now()
            awaitCancellation()
        }

        val passed = maestroLogOf(flow).lastOrNull { it.isNotBlank() }.orEmpty()
        val failed = maestroLogOf(flow, failing).lastOrNull { it.isNotBlank() }.orEmpty()
        val notLoaded = maestroLogOf(notLoading).lastOrNull { it.isNotBlank() }.orEmpty()
        val cancelled = maestroLogOf(flow, cancelling, cancel = cancel).lastOrNull { it.isNotBlank() }.orEmpty()

        listOf(passed, failed, notLoaded, cancelled).forEach { assertThat(it).ignoringCase().contains("flow ended") }
        assertThat(passed).contains("Passed")
        assertThat(failed).contains("Failed")
        assertThat(failed).contains("ExpectationFailed")
        assertThat(failed).contains(ELEMENT_NOT_FOUND)
        assertThat(failed).doesNotContain("no element matched")
        assertThat(notLoaded).contains("Failed")
        assertThat(notLoaded).contains("FlowInvalid")
        assertThat(notLoaded).contains(FLOW_INVALID)
        assertThat(cancelled).contains("Cancelled")
        assertThat(cancelled).contains(CANCELLED)
    }

    /**
     * The clock is a port, and the log asks it for the time of every line. Here it throws once, the first time it
     * is asked after the script engine is closed, which is for the log's last line: no step is open there, so
     * the throw is the execution's failure, as any other there is, and the execution ends as every one does.
     */
    @Test
    fun `a clock that throws for the Maestro log's last line is the execution's failure, and the manifest and FlowFinished still come`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val broken = AtomicBoolean(false)
        val clock = Clock { if (broken.compareAndSet(true, false)) error("the clock is broken") else Instant.now() }

        val breaking = { ports: ExecutionPorts -> ports.copy(scripts = BreakingOnClose(ports.scripts, broken), clock = clock) }
        val execution = execute(flow, ports = breaking)

        assertThat(execution.returned).isNotNull()
        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.failure?.code).isEqualTo(INTERNAL_ERROR)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.outputFiles).containsAtLeast("logs/maestro.log", "manifest.json")
        assertThat(execution.manifest?.entries?.map { it.relativePath }).contains("logs/maestro.log")
        assertThat(execution.events.last()).isEqualTo(execution.events.filterIsInstance<FlowFinished>().single())
        assertThat(broken.get()).isFalse()
    }

    /** "Always" is most use when the flow went wrong: the log is there after a failure and after a cancel. */
    @Test
    fun `the Maestro log is written after a failure and after a cancel`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val failing = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        val cancel = Cancel()
        val cancelling = FakeDevice {
            cancel.now()
            awaitCancellation()
        }

        val failed = execute(flow, failing)
        val cancelled = execute(flow, cancelling, cancel = cancel)

        assertThat(failed.verdict).isEqualTo(Verdict.Failed)
        assertThat(cancelled.verdict).isEqualTo(Verdict.Cancelled)
        listOf(failed, cancelled).forEach { either ->
            assertThat(either.outputFiles).contains("logs/maestro.log")
            assertThat(either.manifest?.entries?.filter { it.kind == ArtifactKind.MAESTRO_LOG }?.map { it.relativePath })
                .containsExactly("logs/maestro.log")
        }
    }

    @Test
    fun `the Maestro log has a line for the start of the flow, with its name`() {
        val flow = """
            appId: com.example
            name: Checkout
            ---
            - tapOn: A
        """

        val log = maestroLogOf(flow)

        assertThat(log.filter { it.contains("flow started", ignoreCase = true) && it.contains("Checkout") }).hasSize(1)
    }

    /** The command's id says which command of the flow it is, and the step's id which occurrence of it. */
    @Test
    fun `the Maestro log has a line for each step that starts, with its command and where it is written`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn: B
        """

        val log = maestroLogOf(flow)

        val started = log.filter { it.contains("started", ignoreCase = true) && it.contains("tapOn") }
        assertThat(started).hasSize(2)
        assertThat(started[0]).ignoringCase().contains("step 0")
        assertThat(started[0]).contains(CommandIds.inFlow(FlowList.Commands, 0))
        assertThat(started[0]).contains("flow.yaml:3")
        assertThat(started[1]).ignoringCase().contains("step 1")
        assertThat(started[1]).contains(CommandIds.inFlow(FlowList.Commands, 1))
        assertThat(started[1]).contains("flow.yaml:4")
    }

    /**
     * Why is the failure's type and its code. Its message is not on the line: a message can repeat a value the
     * flow evaluated. A skipped step says why it was skipped.
     */
    @Test
    fun `the Maestro log has a line for each step that finishes, with how it ended and why`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn:
                text: B
                optional: true
            - runFlow:
                when:
                  visible: Cookies
                commands:
                  - tapOn: Accept
            - tapOn: C
        """
        val look = AssertVisibleStep(element(text = "Cookies", timeoutMs = 0, stable = false))
        val device = FakeDevice(
            TapOnStep(element(text = "B")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "nothing matched B")),
            look to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "nothing matched Cookies")),
            TapOnStep(element(text = "C")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "nothing matched C")),
        )

        val log = maestroLogOf(flow, device)

        val finished = log.filter { it.contains("finished", ignoreCase = true) && it.contains("step", ignoreCase = true) }
        assertThat(finished).hasSize(4)
        assertThat(finished[0]).ignoringCase().contains("step 0")
        assertThat(finished[0]).contains("tapOn")
        assertThat(finished[0]).contains(CommandIds.inFlow(FlowList.Commands, 0))
        assertThat(finished[0]).ignoringCase().contains("passed")
        assertThat(finished[1]).ignoringCase().contains("warned")
        assertThat(finished[1]).contains("ExpectationFailed")
        assertThat(finished[1]).contains(ELEMENT_NOT_FOUND)
        assertThat(finished[2]).contains("runFlow")
        assertThat(finished[2]).ignoringCase().contains("skipped")
        assertThat(finished[2]).ignoringCase().contains("condition did not hold")
        assertThat(finished[3]).ignoringCase().contains("failed")
        assertThat(finished[3]).contains("ExpectationFailed")
        assertThat(finished[3]).contains(ELEMENT_NOT_FOUND)
        assertThat(log.filter { it.contains("nothing matched") }).isEmpty()
    }

    /**
     * The value reaches the device, a condition, a script's console and what a script throws, and the failure
     * the device gives repeats it. The log is a file of the bundle, which is kept and passed on, so it has none
     * of them.
     */
    @Test
    fun `the Maestro log holds no value the flow evaluated and nothing a script printed or threw`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{PASSWORD}
            - runFlow:
                when:
                  visible: ${'$'}{PASSWORD}
                commands:
                  - tapOn: A
            - tapOn:
                text: ${'$'}{PASSWORD}
                optional: true
            - runScript: bad.js
        """
        val files = mapOf("bad.js" to """console.log("printed " + PASSWORD); throw new Error("token=" + PASSWORD)""")
        val notFound = StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched hunter2", "looked for hunter2"))
        val device = FakeDevice(
            AssertVisibleStep(element(text = "hunter2", timeoutMs = 0, stable = false)) to notFound,
            TapOnStep(element(text = "hunter2")) to notFound,
        )
        val steps = CopyOnWriteArrayList<StepFinished>()
        val noting = object : FlowListener {
            override suspend fun onStepFinished(event: StepFinished) {
                steps += event
            }
        }

        val log = maestroLogOf(flow, device, files, env = mapOf("PASSWORD" to "hunter2"), listeners = listOf(noting))

        assertThat(device.steps).contains(InputTextStep("hunter2"))
        assertThat(steps.map { it.outcome::class }).containsExactly(
            StepOutcome.Passed::class,
            StepOutcome.Skipped::class,
            StepOutcome.Warned::class,
            StepOutcome.Failed::class,
        ).inOrder()
        assertThat(steps.last().failure?.message).contains("hunter2")
        assertThat(steps.last().consoleOutput).containsExactly("printed hunter2")
        assertThat(log.filter { it.contains("finished", ignoreCase = true) }).hasSize(4)
        assertThat(log.filter { it.contains("hunter2") }).isEmpty()
    }

    /** What a listener throws can say anything, a step's description included, so the line has its type alone. */
    @Test
    fun `the Maestro log's line for a listener that throws has the type of what was thrown and not its message`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{PASSWORD}
        """
        val throwing = object : FlowListener {
            override suspend fun onStepStarted(event: StepStarted): Unit = throw IllegalStateException("saw ${event.description}")
        }

        val log = maestroLogOf(flow, env = mapOf("PASSWORD" to "hunter2"), listeners = listOf(throwing))

        val threw = log.filter { it.contains("listener", ignoreCase = true) && it.contains("onStepStarted") }
        assertThat(threw).hasSize(1)
        assertThat(threw.single()).contains("IllegalStateException")
        assertThat(log.filter { it.contains("hunter2") }).isEmpty()
    }

    /**
     * The log is the last file written, so it can name every file but itself. A file the executor names has its
     * path on the line. One a command names has its kind and its step and no path: the name is a value the flow
     * evaluated.
     */
    @Test
    fun `the Maestro log has a line for each file written before it`() {
        val flow = """
            appId: com.example
            ---
            - takeScreenshot: ${'$'}{NAME}
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val log = maestroLogOf(flow, device, env = mapOf("NAME" to "home-hunter2"))

        val wrote = log.filter { it.contains("wrote", ignoreCase = true) }
        assertThat(wrote).hasSize(3)
        assertThat(wrote[0]).contains(ArtifactKind.TAKE_SCREENSHOT.name)
        assertThat(wrote[0]).ignoringCase().contains("step 0")
        assertThat(wrote.filter { it.contains("screenshots/step-001.png") }).hasSize(1)
        assertThat(wrote.filter { it.contains("screen-hierarchy/step-001.json") }).hasSize(1)
        assertThat(log.filter { it.contains("hunter2") }).isEmpty()
    }

    @Test
    fun `a listener that throws does not change the verdict and later listeners still get the event`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val throwsFromEveryMethod = object : FlowListener {
            override suspend fun onFlowStarted(event: FlowStarted): Unit = error("onFlowStarted threw")

            override suspend fun onStepStarted(event: StepStarted): Unit = error("onStepStarted threw")

            override suspend fun onStepFinished(event: StepFinished): Unit = error("onStepFinished threw")

            override suspend fun onArtifactWritten(event: ArtifactWritten): Unit = error("onArtifactWritten threw")

            override suspend fun onFlowFinished(event: FlowFinished): Unit = error("onFlowFinished threw")
        }
        val after = RecordingFlowListener()

        val execution = execute(flow, listeners = listOf(throwsFromEveryMethod, after))

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(execution.failure).isNull()
        assertThat(after.events).isNotEmpty()
        assertThat(after.events).containsExactlyElementsIn(execution.events).inOrder()
    }

    /** The listener's wait is a coroutine `delay`, as a listener that writes to a socket would suspend. */
    @Test
    fun `each listener call is awaited before the executor moves on`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val order = CopyOnWriteArrayList<String>()
        val slow = object : FlowListener {
            override suspend fun onStepStarted(event: StepStarted) {
                delay(LISTENER_TAKES_MS)
                order += "listener done"
            }
        }
        val device = FakeDevice {
            order += "performed"
            StepOutcome.Passed
        }

        execute(flow, device, listeners = listOf(slow))

        assertThat(order).containsExactly("listener done", "performed").inOrder()
    }

    @Test
    fun `the caller's listeners are called in the order given`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val calls = CopyOnWriteArrayList<Pair<String, FlowEvent>>()
        val listeners = listOf(NotingListener("first", calls), NotingListener("second", calls))

        val execution = execute(flow, listeners = listeners)

        val kinds = execution.events.map { it::class }
        assertThat(kinds).containsAtLeast(StepStarted::class, StepFinished::class, FlowFinished::class)
        val firstThenSecond = execution.events.flatMap { listOf("first" to it, "second" to it) }
        assertThat(calls).containsExactlyElementsIn(firstThenSecond).inOrder()
    }

    /**
     * What is held is the order of the listeners for one event: when the caller's listener is given the failed
     * step's `StepFinished`, evidence capture has had it already, and has asked the device for the screen. The
     * `ArtifactWritten` for that screenshot reaches the caller after this `StepFinished`, which is another case's
     * to hold: `a file evidence capture writes for an event is announced after that event`.
     */
    @Test
    fun `the shipped listeners are called before the caller's`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        val capturesWhenTheCallerHeard = CopyOnWriteArrayList<Int>()
        val callers = object : FlowListener {
            override suspend fun onStepFinished(event: StepFinished) {
                capturesWhenTheCallerHeard += device.captures
            }
        }

        execute(flow, device, listeners = listOf(callers))

        assertThat(capturesWhenTheCallerHeard).containsExactly(1)
    }

    @Test
    fun `step evidence reaches a listener that asks for it`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice()
        device.evidence = {
            StepEvidence(
                element = ElementEvidence(
                    bounds = Bounds(1, 2, 30, 40),
                    tapPoint = Point(16, 22),
                    attached = true,
                    visible = true,
                    enabled = null,
                    hittable = true,
                    stable = true,
                ),
                waitedMs = 120,
                notFoundReason = null,
            )
        }

        val execution = execute(flow, device)

        assertThat(execution.evidence.keys).containsExactly(0)
        assertThat(execution.evidence[0]).isEqualTo(
            StepEvidence(ElementEvidence(Bounds(1, 2, 30, 40), Point(16, 22), true, true, null, true, true), 120, null),
        )
        assertThat(execution.evidence[0]?.element?.enabled).isNull()
    }

    /**
     * The tap landed at (20, 30), which is not the middle of the bounds, (16, 22): `centerX` and `centerY` are
     * where the tap went.
     */
    @Test
    fun `the step trace has one line per step, with the chosen element`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn: B
        """
        val device = FakeDevice(
            TapOnStep(element(text = "B")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        device.evidence = { step ->
            if (step == TapOnStep(element(text = "A"))) {
                StepEvidence(ElementEvidence(Bounds(1, 2, 30, 40), Point(20, 30), true, true, null, true, true), 120, null)
            } else {
                StepEvidence(null, 5000, "no element matched")
            }
        }
        val trace = StringBuilder()

        execute(flow, device, listeners = listOf(stepTraceListener(trace)))

        val json = ObjectMapper()
        val lines = trace.lines().filter { it.isNotBlank() }
        assertThat(lines).hasSize(2)
        assertThat(json.readTree(lines[0])).isEqualTo(
            json.readTree(
                """{"stepIndex":0,"backendId":"maestro3","command":{"type":"tapOn"},"verdict":"PASS",""" +
                    """"chosenElement":{"x":1,"y":2,"width":30,"height":40,"centerX":20,"centerY":30}}""",
            ),
        )
        assertThat(json.readTree(lines[1])).isEqualTo(
            json.readTree(
                """{"stepIndex":1,"backendId":"maestro3","command":{"type":"tapOn"},"verdict":"FAIL",""" +
                    """"error":{"type":"element_not_found","message":"no element matched"}}""",
            ),
        )
    }

    /**
     * The lines of the Maestro log of an execution of [flow], read by a listener of the caller's.
     *
     * @param listeners the caller's other listeners, which come before the one that reads the log.
     */
    private fun maestroLogOf(
        flow: String,
        device: FakeDevice = FakeDevice(),
        files: Map<String, String> = emptyMap(),
        env: Map<String, String> = emptyMap(),
        listeners: List<FlowListener> = emptyList(),
        cancel: Cancel = Cancel(),
    ): List<String> {
        val reading = ReadingTheLog()

        execute(flow, device, files, env, options = reading.options, listeners = listeners + reading, cancel = cancel)

        return reading.lines
    }

    /** The bounds are 30 by 40 from (10, 20), so their middle is (25, 40). */
    @Test
    fun `the step trace's chosen element has the middle of its bounds where the step did not tap`() {
        val flow = """
            appId: com.example
            ---
            - assertVisible: A
        """
        val device = FakeDevice()
        val notTapped = ElementEvidence(Bounds(10, 20, 30, 40), tapPoint = null, true, true, null, null, true)
        device.evidence = { StepEvidence(notTapped, 120, null) }
        val trace = StringBuilder()

        execute(flow, device, listeners = listOf(stepTraceListener(trace)))

        val json = ObjectMapper()
        val lines = trace.lines().filter { it.isNotBlank() }
        assertThat(lines).hasSize(1)
        assertThat(json.readTree(lines.single())).isEqualTo(
            json.readTree(
                """{"stepIndex":0,"backendId":"maestro3","command":{"type":"assertVisible"},"verdict":"PASS",""" +
                    """"chosenElement":{"x":10,"y":20,"width":30,"height":40,"centerX":25,"centerY":40}}""",
            ),
        )
    }

    /** Neither is the app's doing: the device went away, or Maestro itself threw. */
    @Test
    fun `the step trace's verdict is ERROR for a device that is gone and for a failure inside Maestro`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val gone = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(DeviceUnavailable(DEVICE_UNAVAILABLE, "the device is gone")),
        )
        val throwing = FakeDevice { error("boom") }
        val traceOfGone = StringBuilder()
        val traceOfThrowing = StringBuilder()

        execute(flow, gone, listeners = listOf(stepTraceListener(traceOfGone)))
        execute(flow, throwing, listeners = listOf(stepTraceListener(traceOfThrowing)))

        val json = ObjectMapper()
        val ofGone = json.readTree(traceOfGone.lines().single { it.isNotBlank() })
        val ofThrowing = json.readTree(traceOfThrowing.lines().single { it.isNotBlank() })
        assertThat(ofGone["verdict"].asText()).isEqualTo("ERROR")
        assertThat(ofGone["error"]["type"].asText()).isEqualTo(DEVICE_UNAVAILABLE)
        assertThat(ofThrowing["verdict"].asText()).isEqualTo("ERROR")
        assertThat(ofThrowing["error"]["type"].asText()).isEqualTo(INTERNAL_ERROR)
    }

    /** The flow goes on after both, so neither is a `FAIL`. The warned step still says what it did not find. */
    @Test
    fun `the step trace's verdict is PASS for a skipped step and for a warned one, which keeps its error`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  visible: Cookies
                commands:
                  - tapOn: Accept
            - tapOn:
                text: A
                optional: true
        """
        val look = AssertVisibleStep(element(text = "Cookies", timeoutMs = 0, stable = false))
        val device = FakeDevice(
            look to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        val trace = StringBuilder()

        val execution = execute(flow, device, listeners = listOf(stepTraceListener(trace)))

        assertThat(execution.steps.map { it.outcome }).containsExactly(Skipped, Warned).inOrder()
        val json = ObjectMapper()
        val lines = trace.lines().filter { it.isNotBlank() }
        assertThat(lines).hasSize(2)
        assertThat(json.readTree(lines[0])).isEqualTo(
            json.readTree("""{"stepIndex":0,"backendId":"maestro3","command":{"type":"runFlow"},"verdict":"PASS"}"""),
        )
        assertThat(json.readTree(lines[1])).isEqualTo(
            json.readTree(
                """{"stepIndex":1,"backendId":"maestro3","command":{"type":"tapOn"},"verdict":"PASS",""" +
                    """"error":{"type":"element_not_found","message":"no element matched"}}""",
            ),
        )
    }

    /** Notes each event it is given in a list it shares with another, under its own name. */
    private class NotingListener(private val name: String, private val calls: MutableList<Pair<String, FlowEvent>>) : FlowListener {
        override suspend fun onFlowStarted(event: FlowStarted) {
            calls += name to event
        }

        override suspend fun onStepStarted(event: StepStarted) {
            calls += name to event
        }

        override suspend fun onStepFinished(event: StepFinished) {
            calls += name to event
        }

        override suspend fun onArtifactWritten(event: ArtifactWritten) {
            calls += name to event
        }

        override suspend fun onFlowFinished(event: FlowFinished) {
            calls += name to event
        }
    }

    /**
     * Reads the Maestro log when it is announced: the harness deletes the output directory before it returns, and
     * the log is complete then. An execution is given both this listener and its [options].
     */
    private class ReadingTheLog : FlowListener {
        private val outputDir = AtomicReference<Path>()
        private val text = AtomicReference("")

        /** Notes the output directory of the options it is given, and changes nothing. */
        val options: (FlowOptions) -> FlowOptions = { options -> options.also { outputDir.set(it.outputDir) } }

        /** The lines of the log, or one empty line when no log was announced. */
        val lines: List<String>
            get() = text.get().lines()

        override suspend fun onArtifactWritten(event: ArtifactWritten) {
            if (event.kind == ArtifactKind.MAESTRO_LOG) text.set(Files.readString(outputDir.get().resolve(event.relativePath)))
        }
    }

    /** The artifact writer it is given, with a disk that fails for the screenshot at the end and for nothing else. */
    private class RefusingTheFinalScreenshot(private val real: ArtifactSink) : ArtifactSink by real {
        override suspend fun write(stepId: Int?, kind: ArtifactKind, format: ArtifactFormat, name: String, bytes: ByteArray): ArtifactWrite =
            if (name == "final") throw IOException("no space left on device") else real.write(stepId, kind, format, name, bytes)
    }

    /** The script engine it is given, which sets [broken] once it is closed: the flow and its hooks have ended by then. */
    private class BreakingOnClose(private val real: Scripts, private val broken: AtomicBoolean) : Scripts by real {
        override fun close() {
            real.close()
            broken.set(true)
        }
    }

    private companion object {
        const val LISTENER_TAKES_MS = 100L

        /** A cap no case reaches: the harness gives an execution 30 seconds. */
        const val LONGER_THAN_THE_HARNESS_WAITS_MS = 60_000L
    }
}
