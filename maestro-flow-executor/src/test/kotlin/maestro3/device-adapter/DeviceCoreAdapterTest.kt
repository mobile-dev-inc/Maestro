package maestro.flowexecutor.maestro3.deviceadapter

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.mobile.devicecore.prototype.api.AbsentVia
import dev.mobile.devicecore.prototype.api.Actionability
import dev.mobile.devicecore.prototype.api.AppId
import dev.mobile.devicecore.prototype.api.Crash
import dev.mobile.devicecore.prototype.api.EvidenceSource
import dev.mobile.devicecore.prototype.api.Outcome
import dev.mobile.devicecore.prototype.api.Rect
import dev.mobile.devicecore.prototype.api.SelectorEvidence
import dev.mobile.devicecore.prototype.api.Signal
import dev.mobile.devicecore.prototype.api.absent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.FailureCodes.APP_CRASHED
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.behavior.PNG_1X1
import maestro.flowexecutor.maestro3.commands.AssertNotVisibleStep
import maestro.flowexecutor.maestro3.commands.AssertVisibleStep
import maestro.flowexecutor.maestro3.commands.DeviceStep
import maestro.flowexecutor.maestro3.commands.InputTextStep
import maestro.flowexecutor.maestro3.commands.LaunchAppStep
import maestro.flowexecutor.maestro3.commands.TakeScreenshotStep
import maestro.flowexecutor.maestro3.commands.TapAtPointStep
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import maestro.flowexecutor.maestro3.commands.point
import maestro.flowexecutor.maestro3.commands.selector
import maestro.flowexecutor.maestro3.interpreter.Bounds
import maestro.flowexecutor.maestro3.interpreter.ElementEvidence
import maestro.flowexecutor.maestro3.interpreter.Performed
import maestro.flowexecutor.maestro3.interpreter.Point
import maestro.flowexecutor.maestro3.interpreter.StepEvidence
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import dev.mobile.devicecore.prototype.api.Point as DevicePoint

/**
 * What the device adapter asks of device-core for each step, and what it gives back, against a device that
 * records its calls. One case per step type, then the methods the lifecycle and the listeners use, then evidence.
 */
class DeviceCoreAdapterTest {
    private val device = RecordingDevice()
    private val adapter = DeviceCoreAdapter(device, platform = null)

    @Test
    fun `a tap on an element`() {
        val element = element(text = "A")

        val performed = perform(TapOnStep(element))

        assertThat(device.calls).containsExactly("screen.tap($element)")
        assertThat(performed.outcome).isEqualTo(StepOutcome.Passed)
    }

    @Test
    fun `a tap at a point`() {
        val point = point(xPercent = 50.0, yPercent = 25.0)

        val performed = perform(TapAtPointStep(point))

        assertThat(device.calls).containsExactly("screen.tap($point)")
        assertThat(performed.outcome).isEqualTo(StepOutcome.Passed)
    }

    @Test
    fun `an assertion waits for the element`() {
        val element = element(text = "A", timeoutMs = 9000)

        val performed = perform(AssertVisibleStep(element))

        assertThat(device.calls).containsExactly("screen.waitFor($element)")
        assertThat(performed.outcome).isEqualTo(StepOutcome.Passed)
    }

    @Test
    fun `an absence check waits for absence`() {
        val gone = selector(text = "A").absent(0)

        val performed = perform(AssertNotVisibleStep(gone))

        assertThat(device.calls).containsExactly("screen.waitFor($gone)")
        assertThat(performed.outcome).isEqualTo(StepOutcome.Passed)
    }

    @Test
    fun `typing goes to the keyboard`() {
        val performed = perform(InputTextStep("hello"))

        assertThat(device.calls).containsExactly("keyboard.type(hello)")
        assertThat(performed.outcome).isEqualTo(StepOutcome.Passed)
    }

    @Test
    fun `a launch`() {
        val performed = perform(LaunchAppStep(AppId("com.example")))

        assertThat(device.calls).containsExactly("launchApp(com.example)")
        assertThat(performed.outcome).isEqualTo(StepOutcome.Passed)
    }

    @Test
    fun `a screenshot comes back as bytes`() {
        val performed = perform(TakeScreenshotStep("home"))

        assertThat(device.calls).containsExactly("screen.screenshot()")
        assertThat(performed.outcome).isEqualTo(StepOutcome.Passed)
        assertThat(performed.screenshot).isEqualTo(PNG_1X1)
    }

    @Test
    fun `a capture of the screen that fails leaves that part out and does not throw`() {
        device.screenshotAnswers = { error("no screenshot") }
        val withoutScreenshot = runBlocking { adapter.captureScreen() }

        val second = RecordingDevice().apply { elementsAnswers = { error("no hierarchy") } }
        val withoutHierarchy = runBlocking { DeviceCoreAdapter(second, platform = null).captureScreen() }

        assertThat(withoutScreenshot.screenshotPng).isNull()
        assertThat(withoutScreenshot.hierarchyJson).isNotNull()
        assertThat(withoutHierarchy.screenshotPng).isEqualTo(PNG_1X1)
        assertThat(withoutHierarchy.hierarchyJson).isNull()
    }

    /** "Never throws" is about what could not be captured. A cancel is not that, and swallowing one would hide it. */
    @Test
    fun `a cancel while the screen is captured is rethrown`() {
        device.screenshotAnswers = { throw CancellationException("cancelled while taking the screenshot") }
        val second = RecordingDevice().apply {
            elementsAnswers = { throw CancellationException("cancelled while reading the hierarchy") }
        }

        assertThrows<CancellationException> { runBlocking { adapter.captureScreen() } }
        assertThrows<CancellationException> { runBlocking { DeviceCoreAdapter(second, platform = null).captureScreen() } }
    }

    @Test
    fun `crash reports an AppCrashed with the platform's report as detail`() {
        device.crashAnswers = { crashOf(it) }

        val crash = runBlocking { adapter.crash(AppId("com.example")) }

        assertThat(device.calls).containsExactly("crashOrNull(com.example)")
        assertThat(crash).isInstanceOf(AppCrashed::class.java)
        assertThat(crash?.code).isEqualTo(APP_CRASHED)
        assertThat(crash?.detail).isEqualTo(REPORT)
    }

    /** An adapter that never reported a crash would pass this, so it is first seen to report one. */
    @Test
    fun `a crash check that could not be made gives null`() {
        device.crashAnswers = { crashOf(it) }
        assertWithMessage("a crash check that can be made, before one that cannot")
            .that(runBlocking { adapter.crash(AppId("com.example")) }).isNotNull()
        device.crashAnswers = { throw IllegalStateException("no report") }

        val crash = runBlocking { adapter.crash(AppId("com.example")) }

        assertThat(crash).isNull()
    }

    /** A check that is cancelled is not one that "could not be made": the cancel goes on to whoever cancelled. */
    @Test
    fun `a cancel during the crash check is rethrown`() {
        device.crashAnswers = { throw CancellationException("cancelled while asking") }

        assertThrows<CancellationException> { runBlocking { adapter.crash(AppId("com.example")) } }
    }

    @Test
    fun `evidence carries the bounds, the tap point and the flags`() {
        device.tapAnswers = { element ->
            RecordingDevice.acted(element.toString()).copy(
                actionability = Actionability(
                    attached = Signal(true, EvidenceSource.MEASURED),
                    visible = Signal(true, EvidenceSource.MEASURED),
                    enabled = Signal(false, EvidenceSource.UNAVAILABLE),
                    hittable = Signal(true, EvidenceSource.INFERRED),
                    stable = Signal(false, EvidenceSource.MEASURED),
                ),
                injectPoint = DevicePoint(x = 60, y = 40),
                waitedMs = 120,
                actedOn = Rect(x = 10, y = 20, width = 100, height = 40),
            )
        }

        val performed = perform(TapOnStep(element(text = "A")))

        val chosen = ElementEvidence(
            bounds = Bounds(x = 10, y = 20, width = 100, height = 40),
            tapPoint = Point(x = 60, y = 40),
            attached = true,
            visible = true,
            enabled = null,
            hittable = true,
            stable = false,
        )
        assertThat(performed.evidence).isEqualTo(StepEvidence(chosen, waitedMs = 120, notFoundReason = null))
    }

    /**
     * Two ways to find no element: nothing matched the selector, and one element matched it and the wait ran out
     * all the same. The reasons are the adapter's own words, so they are held to being there and to differing.
     */
    @Test
    fun `an absent element says why`() {
        val reasons = listOf(0, 1).map { matched ->
            device.tapAnswers = { element ->
                RecordingDevice.acted(element.toString()).copy(
                    outcome = Outcome.Absent(
                        AbsentVia.CAP_WHILE_QUIET,
                        capMs = element.withinMs,
                        selector = SelectorEvidence(element.selector, matched = matched),
                    ),
                    waitedMs = element.withinMs,
                )
            }

            val performed = perform(TapOnStep(element(text = "A")))

            assertThat(performed.evidence?.element).isNull()
            performed.evidence?.notFoundReason
        }

        assertThat(reasons[0]).isNotEmpty()
        assertThat(reasons[1]).isNotEmpty()
        assertThat(reasons[0]).isNotEqualTo(reasons[1])
    }

    /** An adapter that gave no evidence at all would pass this, so a tap on an element is first seen to give some. */
    @Test
    fun `a step with no element gives no evidence`() {
        assertWithMessage("the evidence of a tap on an element, before the steps that have none")
            .that(perform(TapOnStep(element(text = "A"))).evidence).isNotNull()

        val typed = perform(InputTextStep("hello"))
        val launched = perform(LaunchAppStep(AppId("com.example")))

        assertThat(typed.outcome).isEqualTo(StepOutcome.Passed)
        assertThat(typed.evidence).isNull()
        assertThat(launched.outcome).isEqualTo(StepOutcome.Passed)
        assertThat(launched.evidence).isNull()
    }

    @Test
    fun `a cancel is rethrown, never turned into a failure`() {
        device.waitAnswers = { throw CancellationException("cancelled while waiting") }
        device.tapAnswers = { throw CancellationException("cancelled while tapping") }

        assertThrows<CancellationException> { perform(AssertVisibleStep(element(text = "A"))) }
        assertThrows<CancellationException> { perform(TapOnStep(element(text = "A"))) }
    }

    private fun perform(step: DeviceStep): Performed = runBlocking { adapter.perform(step) }

    private fun crashOf(app: AppId): Crash = object : Crash {
        override val appId = app

        override suspend fun report(timeoutMs: Long): String = REPORT
    }

    private companion object {
        const val REPORT = "the platform's report of the crash"
    }
}
