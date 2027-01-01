package maestro.flowexecutor.maestro3.deviceadapter

import com.fasterxml.jackson.databind.ObjectMapper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.mobile.devicecore.prototype.api.AbsentVia
import dev.mobile.devicecore.prototype.api.Actionability
import dev.mobile.devicecore.prototype.api.AppId
import dev.mobile.devicecore.prototype.api.Crash
import dev.mobile.devicecore.prototype.api.Display
import dev.mobile.devicecore.prototype.api.EvidenceSource
import dev.mobile.devicecore.prototype.api.FoundVia
import dev.mobile.devicecore.prototype.api.ImageFormat
import dev.mobile.devicecore.prototype.api.Orientation
import dev.mobile.devicecore.prototype.api.Outcome
import dev.mobile.devicecore.prototype.api.Rect
import dev.mobile.devicecore.prototype.api.Resolution
import dev.mobile.devicecore.prototype.api.ResolvedChannel
import dev.mobile.devicecore.prototype.api.ScreenElement
import dev.mobile.devicecore.prototype.api.ScreenRead
import dev.mobile.devicecore.prototype.api.Screenshot
import dev.mobile.devicecore.prototype.api.SearchedSurface
import dev.mobile.devicecore.prototype.api.Selector
import dev.mobile.devicecore.prototype.api.SelectorEvidence
import dev.mobile.devicecore.prototype.api.SelectorWithState
import dev.mobile.devicecore.prototype.api.Signal
import dev.mobile.devicecore.prototype.api.Sourced
import dev.mobile.devicecore.prototype.api.State
import dev.mobile.devicecore.prototype.api.StateEvidence
import dev.mobile.devicecore.prototype.api.StateOutcome
import dev.mobile.devicecore.prototype.api.absent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.FailureCodes.APP_CRASHED
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.behavior.PNG_1X1
import maestro.flowexecutor.maestro3.commands.AssertNotVisibleStep
import maestro.flowexecutor.maestro3.commands.AssertVisibleStep
import maestro.flowexecutor.maestro3.commands.DevicePlatform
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
import maestro.flowexecutor.maestro3.interpreter.Caps
import maestro.flowexecutor.maestro3.interpreter.ElementEvidence
import maestro.flowexecutor.maestro3.interpreter.Performed
import maestro.flowexecutor.maestro3.interpreter.Point
import maestro.flowexecutor.maestro3.interpreter.StepEvidence
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import dev.mobile.devicecore.prototype.api.AppCrashed as DeviceCoreAppCrashed
import dev.mobile.devicecore.prototype.api.Point as DevicePoint

/**
 * What the device adapter asks of device-core for each step, and what it gives back, against a device that
 * records its calls. One case per step type, then the methods the lifecycle and the listeners use, then evidence.
 */
class DeviceCoreAdapterTest {
    private val device = RecordingDevice()
    private val adapter = DeviceCoreAdapter(device, platform = null)

    /** How long each crash made by [crashOf] was asked to wait for its report, in the order asked. */
    private val reportWaitsMs = mutableListOf<Long>()

    /** A device-core device does not say which platform it is. */
    @Test
    fun `the platform is the one whoever connected the device gave`() {
        assertThat(DeviceCoreAdapter(device, platform = DevicePlatform.Ios).platform).isEqualTo(DevicePlatform.Ios)
        assertThat(adapter.platform).isNull()
    }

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

    /**
     * A button inside a panel, and a title device-core cannot say the containers of. An element is written with
     * the four names a selector can find it by, null where it has none, its bounds, and the places in the list of
     * the elements it is inside: an empty list for none, and null where device-core cannot say. Its flags are not
     * written.
     */
    @Test
    fun `the hierarchy is the elements in the order read, each with its names, its bounds and what it is inside`() {
        val panel = ScreenElement(
            text = null,
            label = "Checkout",
            placeholder = null,
            id = "panel",
            bounds = Rect(x = 0, y = 100, width = 400, height = 300),
            insideOf = emptyList(),
            actionability = FLAGS,
        )
        val button = ScreenElement(
            text = "Pay",
            label = null,
            placeholder = null,
            id = null,
            bounds = Rect(x = 20, y = 120, width = 80, height = 40),
            insideOf = listOf(0),
            actionability = FLAGS,
        )
        val title = button.copy(text = "Your order", bounds = Rect(x = 20, y = 40, width = 200, height = 30), insideOf = null)
        device.elementsAnswers = { ScreenRead.Elements(listOf(panel, button, title)) }

        val hierarchy = runBlocking { adapter.captureScreen() }.hierarchyJson

        val expected = """
            {"elements": [
              {"text": null, "label": "Checkout", "placeholder": null, "id": "panel",
               "bounds": {"x": 0, "y": 100, "width": 400, "height": 300}, "insideOf": []},
              {"text": "Pay", "label": null, "placeholder": null, "id": null,
               "bounds": {"x": 20, "y": 120, "width": 80, "height": 40}, "insideOf": [0]},
              {"text": "Your order", "label": null, "placeholder": null, "id": null,
               "bounds": {"x": 20, "y": 40, "width": 200, "height": 30}, "insideOf": null}
            ]}
        """
        assertThat(JSON.readTree(hierarchy)).isEqualTo(JSON.readTree(expected))
    }

    /** A screen that was read and holds nothing has a hierarchy, with no elements. One that was not read has none. */
    @Test
    fun `a screen device-core could not read has no hierarchy`() {
        assertWithMessage("the hierarchy of a screen that was read, before one that was not")
            .that(runBlocking { adapter.captureScreen() }.hierarchyJson).isNotNull()
        device.elementsAnswers = { ScreenRead.Unreadable("a web page on the screen could not be read") }

        val capture = runBlocking { adapter.captureScreen() }

        assertThat(capture.hierarchyJson).isNull()
        assertThat(capture.screenshotPng).isEqualTo(PNG_1X1)
    }

    /** What device-core throws for a member a platform has not built is an `Error`, and not an `Exception`. */
    @Test
    fun `a capture of the screen on a device that has not built it leaves both parts out and does not throw`() {
        val capture = runBlocking { DeviceCoreAdapter(UnbuiltDevice(), platform = null).captureScreen() }

        assertThat(capture.screenshotPng).isNull()
        assertThat(capture.hierarchyJson).isNull()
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

    /** Reading the elements is the slow call, and a screenshot from before a step keeps none of them. */
    @Test
    fun `a screenshot alone is taken without reading the elements`() {
        val screenshot = runBlocking { adapter.captureScreenshot() }

        assertThat(screenshot).isEqualTo(PNG_1X1)
        assertThat(device.calls).containsExactly("screen.screenshot()")
    }

    @Test
    fun `a screenshot alone that cannot be taken is left out and does not throw`() {
        device.screenshotAnswers = { error("no screenshot") }

        val failed = runBlocking { adapter.captureScreenshot() }
        val notBuilt = runBlocking { DeviceCoreAdapter(UnbuiltDevice(), platform = null).captureScreenshot() }

        assertThat(failed).isNull()
        assertThat(notBuilt).isNull()
    }

    @Test
    fun `a cancel while a screenshot alone is taken is rethrown`() {
        device.screenshotAnswers = { throw CancellationException("cancelled while taking the screenshot") }

        assertThrows<CancellationException> { runBlocking { adapter.captureScreenshot() } }
    }

    /**
     * The platform writes the report after the app stops, and device-core has no default for how long to wait
     * for it: it measured up to 9.5 s on an iOS simulator and says a caller that wants the report passes about
     * 10 s. A wait of nothing would lose most reports there.
     */
    @Test
    fun `crash reports an AppCrashed with the platform's report as detail`() {
        device.crashAnswers = { crashOf(it) }

        val crash = runBlocking { adapter.crash(AppId("com.example")) }

        assertThat(device.calls).containsExactly("crashOrNull(com.example)")
        assertThat(crash).isInstanceOf(AppCrashed::class.java)
        assertThat(crash?.code).isEqualTo(APP_CRASHED)
        assertThat(crash?.message).contains("com.example")
        assertThat(crash?.detail).isEqualTo(REPORT)
        assertThat(reportWaitsMs).containsExactly(10_000L)
    }

    /**
     * The interpreter cuts the whole check off at its cap. A cap no longer than the wait for the report would cut
     * off every check that has to wait for one, and a check that is cut off reports no crash at all.
     */
    @Test
    fun `the wait for a crash report is shorter than the cap on the crash check`() {
        device.crashAnswers = { crashOf(it) }

        runBlocking { adapter.crash(AppId("com.example")) }

        assertThat(reportWaitsMs.single()).isLessThan(Caps().crashCheckMs)
    }

    /** On a host that executes the same app all day the platform often saves no report, and that says nothing of the crash. */
    @Test
    fun `a crash the platform wrote no report for is an AppCrashed with no detail`() {
        device.crashAnswers = { app ->
            object : Crash {
                override val appId = app

                override suspend fun report(timeoutMs: Long): String? = null
            }
        }

        val crash = runBlocking { adapter.crash(AppId("com.example")) }

        assertThat(crash?.code).isEqualTo(APP_CRASHED)
        assertThat(crash?.detail).isNull()
    }

    /** The app crashed whether or not the platform's report can be read, so the crash is reported without it. */
    @Test
    fun `a crash whose report could not be fetched is still an AppCrashed, with no detail`() {
        device.crashAnswers = { app ->
            object : Crash {
                override val appId = app

                override suspend fun report(timeoutMs: Long): String = throw IOException("the report could not be read")
            }
        }

        val crash = runBlocking { adapter.crash(AppId("com.example")) }

        assertThat(crash).isInstanceOf(AppCrashed::class.java)
        assertThat(crash?.code).isEqualTo(APP_CRASHED)
        assertThat(crash?.detail).isNull()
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

    @Test
    fun `a crash check on a device that has not built it gives null`() {
        val crash = runBlocking { DeviceCoreAdapter(UnbuiltDevice(), platform = null).crash(AppId("com.example")) }

        assertThat(crash).isNull()
    }

    /**
     * device-core throws its own `AppCrashed` from a call that ran into the crash, and the crash it carries can
     * give the report. The step does not ask: the report can take seconds, and the crash check after the flow
     * asks for it once.
     */
    @Test
    fun `a step that ran into a crash is an AppCrashed with no detail, and does not ask for the report`() {
        var asked = 0
        val crash = object : Crash {
            override val appId = AppId("com.example")

            override suspend fun report(timeoutMs: Long): String = REPORT.also { asked++ }
        }
        device.tapAnswers = { throw DeviceCoreAppCrashed(crash) }

        val outcome = perform(TapOnStep(element(text = "A"))).outcome

        val failure = (outcome as? StepOutcome.Failed)?.failure
        assertThat(failure).isInstanceOf(AppCrashed::class.java)
        assertThat(failure?.code).isEqualTo(APP_CRASHED)
        assertThat(failure?.detail).isNull()
        assertThat(asked).isEqualTo(0)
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

    /** Android: device-core's coordinates are the screenshot's pixels already. */
    @Test
    fun `at 1 pixel to a device coordinate, evidence's bounds and tap point are device-core's numbers`() {
        pixelsPerDeviceCoordinate(1)
        device.tapAnswers = { element ->
            RecordingDevice.acted(element.toString()).copy(injectPoint = DevicePoint(x = 60, y = 40), actedOn = BOX)
        }

        val chosen = perform(TapOnStep(element(text = "A"))).evidence?.element

        assertThat(chosen?.bounds).isEqualTo(Bounds(x = 10, y = 20, width = 100, height = 40))
        assertThat(chosen?.tapPoint).isEqualTo(Point(x = 60, y = 40))
    }

    /** iOS: device-core's coordinates are points, and a phone's screenshot has 3 pixels to the point. */
    @Test
    fun `at 3 pixels to a device coordinate, evidence's bounds and tap point are three times device-core's numbers`() {
        pixelsPerDeviceCoordinate(3)
        device.tapAnswers = { element ->
            RecordingDevice.acted(element.toString()).copy(injectPoint = DevicePoint(x = 60, y = 40), actedOn = BOX)
        }

        val chosen = perform(TapOnStep(element(text = "A"))).evidence?.element

        assertThat(chosen?.bounds).isEqualTo(Bounds(x = 30, y = 60, width = 300, height = 120))
        assertThat(chosen?.tapPoint).isEqualTo(Point(x = 180, y = 120))
    }

    @Test
    fun `at 3 pixels to a device coordinate, a wait's evidence has its bounds in pixels too`() {
        pixelsPerDeviceCoordinate(3)
        device.waitAnswers = { asked ->
            lastLook(asked, REACHED, Resolution.Resolved(ResolvedChannel.TEXT), box = BOX, waitedMs = 120)
        }

        val seen = perform(AssertVisibleStep(element(text = "A"))).evidence?.element

        assertThat(seen?.bounds).isEqualTo(Bounds(x = 30, y = 60, width = 300, height = 120))
    }

    @Test
    fun `at 3 pixels to a device coordinate, the hierarchy's bounds are in pixels`() {
        pixelsPerDeviceCoordinate(3)
        device.elementsAnswers = { ScreenRead.Elements(listOf(PAY)) }

        val hierarchy = runBlocking { adapter.captureScreen() }.hierarchyJson

        val bounds = JSON.readTree(hierarchy)["elements"][0]["bounds"]
        assertThat(bounds).isEqualTo(JSON.readTree("""{"x": 60, "y": 360, "width": 240, "height": 120}"""))
    }

    /**
     * Two devices the pixels cannot be worked out on: one that has not built `display`, and one whose screenshot
     * is not the shape of its display, which device-core refuses to map. The tap landed all the same.
     */
    @Test
    fun `evidence has no element when the pixels cannot be worked out, and the step keeps its outcome`() {
        val notBuilt: suspend () -> Display = { throw NotImplementedError("Screen.display isn't built for this platform yet") }
        val anotherShape: suspend () -> Display = { Display(width = 100, height = 50, orientation = Orientation.PORTRAIT) }

        listOf(notBuilt, anotherShape).forEach { display ->
            device.displayAnswers = display
            device.tapAnswers = { element ->
                RecordingDevice.acted(element.toString())
                    .copy(actionability = FLAGS, injectPoint = DevicePoint(x = 60, y = 40), waitedMs = 120, actedOn = BOX)
            }

            val performed = perform(TapOnStep(element(text = "A")))

            assertThat(performed.outcome).isEqualTo(StepOutcome.Passed)
            assertThat(performed.evidence).isEqualTo(StepEvidence(element = null, waitedMs = 120, notFoundReason = null))
        }
    }

    @Test
    fun `the hierarchy keeps its elements and has no bounds when the pixels cannot be worked out`() {
        device.displayAnswers = { throw NotImplementedError("Screen.display isn't built for this platform yet") }
        device.elementsAnswers = { ScreenRead.Elements(listOf(PAY)) }

        val hierarchy = runBlocking { adapter.captureScreen() }.hierarchyJson

        val expected = """
            {"elements": [{"text": "Pay", "label": null, "placeholder": null, "id": null, "bounds": null, "insideOf": [0]}]}
        """
        assertThat(JSON.readTree(hierarchy)).isEqualTo(JSON.readTree(expected))
    }

    /**
     * The scale is the device's and does not change, so one screenshot and one read of the display serve every
     * step after. A step with no bounds to convert asks for neither: `a tap on an element` holds that.
     */
    @Test
    fun `the pixels to a device coordinate are worked out once for all the steps`() {
        device.tapAnswers = { element -> RecordingDevice.acted(element.toString()).copy(actedOn = BOX) }

        repeat(2) { perform(TapOnStep(element(text = "A"))) }

        assertThat(device.calls.count { it == "screen.display()" }).isEqualTo(1)
        assertThat(device.calls.count { it == "screen.screenshot()" }).isEqualTo(1)
    }

    /** A capture has a screenshot already, and takes no second one to learn its size. */
    @Test
    fun `a capture of the screen works out the pixels from its own screenshot`() {
        runBlocking { adapter.captureScreen() }

        assertThat(device.calls).containsExactly("screen.screenshot()", "screen.elements()", "screen.display()").inOrder()
    }

    /**
     * device-core's own records give a blocked tap the flags it read and no box, so the case after this one is
     * what a device gives today. Its evidence type can carry the box, and the element is there when it does.
     */
    @Test
    fun `a blocked tap's evidence carries the element device-core found, its flags and a reason`() {
        device.tapAnswers = { element ->
            RecordingDevice.acted(element.toString()).copy(
                outcome = Outcome.Blocked("another element is in front of it"),
                actionability = FLAGS,
                waitedMs = 5000,
                actedOn = BOX,
            )
        }

        val evidence = perform(TapOnStep(element(text = "A"))).evidence

        assertThat(evidence?.element).isEqualTo(SEEN)
        assertThat(evidence?.waitedMs).isEqualTo(5000)
        assertThat(evidence?.notFoundReason).contains("another element is in front of it")
    }

    /**
     * With no box there is no element to carry the flags, so the reason names each flag device-core read as
     * false: in [FLAGS] that is `stable` alone, since `enabled` could not be measured. A blocked tap device-core
     * says nothing more of still has a reason.
     */
    @Test
    fun `a blocked tap with no bounds has no element, and its reason names the flags that were false`() {
        device.tapAnswers = { element ->
            val blocked = Outcome.Blocked("it was still moving when the wait ran out")
            RecordingDevice.acted(element.toString()).copy(outcome = blocked, actionability = FLAGS, waitedMs = 5000)
        }
        val moving = perform(TapOnStep(element(text = "A"))).evidence

        device.tapAnswers = { element -> RecordingDevice.acted(element.toString()).copy(outcome = Outcome.Blocked()) }
        val unexplained = perform(TapOnStep(element(text = "A"))).evidence

        assertThat(moving?.element).isNull()
        assertThat(moving?.waitedMs).isEqualTo(5000)
        assertThat(moving?.notFoundReason).contains("not still")
        assertThat(moving?.notFoundReason).doesNotContain("enabled")
        assertThat(moving?.notFoundReason).contains("it was still moving when the wait ran out")
        assertThat(unexplained?.element).isNull()
        assertThat(unexplained?.notFoundReason).isNotEmpty()
    }

    /** Nothing was looked at, so there is no element and no reason no element matched. The failure's message says the screen could not be read. */
    @Test
    fun `a tap on a screen that could not be read has no element and no reason`() {
        device.tapAnswers = { element ->
            val unread = Outcome.Unavailable("the screen could not be read")
            RecordingDevice.acted(element.toString()).copy(outcome = unread, waitedMs = 5000)
        }

        val performed = perform(TapOnStep(element(text = "A")))

        assertThat(performed.outcome).isInstanceOf(StepOutcome.Failed::class.java)
        assertThat(performed.evidence).isEqualTo(StepEvidence(element = null, waitedMs = 5000, notFoundReason = null))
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

    /**
     * device-core does not always say why nothing was found: a strategy that has not built that part leaves it
     * null. The reason then cannot be either of the other two, since each of those claims something of the selector.
     */
    @Test
    fun `an absent element device-core says nothing more of has a reason of its own`() {
        val reasons = listOf(null, 0, 1).map { matched ->
            device.tapAnswers = { element ->
                val absent = Outcome.Absent(
                    AbsentVia.CAP_WHILE_QUIET,
                    capMs = element.withinMs,
                    selector = matched?.let { SelectorEvidence(element.selector, matched = it) },
                )
                RecordingDevice.acted(element.toString()).copy(outcome = absent)
            }
            perform(TapOnStep(element(text = "A"))).evidence?.notFoundReason
        }

        assertThat(reasons[0]).isNotEmpty()
        assertThat(reasons[0]).isNotEqualTo(reasons[1])
        assertThat(reasons[0]).isNotEqualTo(reasons[2])
    }

    /**
     * A selector of two keys, of which two elements show the text and none has the id. device-core reports the
     * selector as a tree and says which part ran out: the deepest one that matched nothing. The reason names
     * that part and not the whole selector, so it says which key to look at.
     */
    @Test
    fun `the reason names the deepest part of the selector that matched nothing`() {
        device.tapAnswers = { element ->
            val keys = (element.selector as Selector.All).parts
            val searched = SelectorEvidence(
                element.selector,
                matched = 0,
                parts = listOf(SelectorEvidence(keys[0], matched = 2), SelectorEvidence(keys[1], matched = 0)),
            )
            val absent = Outcome.Absent(AbsentVia.CAP_WHILE_QUIET, capMs = element.withinMs, selector = searched)
            RecordingDevice.acted(element.toString()).copy(outcome = absent)
        }

        val reason = perform(TapOnStep(element(text = "Cancel", id = "save"))).evidence?.notFoundReason

        assertThat(reason).contains("save")
        assertThat(reason).doesNotContain("Cancel")
    }

    @Test
    fun `a failed assertion's evidence names the selector that nothing matched`() {
        val element = element(id = "save", timeoutMs = 9000)
        device.waitAnswers = { asked ->
            val nothingMatched = Resolution.Absent(SearchedSurface.WHOLE_SCREEN, SelectorEvidence(asked.selector, matched = 0))
            lastLook(asked, timedOut(asked), nothingMatched, waitedMs = 9000)
        }

        val performed = perform(AssertVisibleStep(element))

        assertThat(performed.outcome).isInstanceOf(StepOutcome.Failed::class.java)
        assertThat(performed.evidence?.element).isNull()
        assertThat(performed.evidence?.waitedMs).isEqualTo(9000)
        assertThat(performed.evidence?.notFoundReason).contains("save")
    }

    @Test
    fun `a failed absence check's evidence carries the element that was still there`() {
        device.waitAnswers = { asked ->
            lastLook(asked, timedOut(asked), Resolution.Resolved(ResolvedChannel.TEXT), box = BOX, waitedMs = 3000)
        }

        val performed = perform(AssertNotVisibleStep(selector(text = "A").absent(3000)))

        assertThat(performed.outcome).isInstanceOf(StepOutcome.Failed::class.java)
        assertThat(performed.evidence).isEqualTo(StepEvidence(SEEN, waitedMs = 3000, notFoundReason = null))
    }

    @Test
    fun `a passed assertion's evidence carries what device-core measured`() {
        device.waitAnswers = { asked ->
            lastLook(asked, REACHED, Resolution.Resolved(ResolvedChannel.TEXT), box = BOX, waitedMs = 120)
        }

        val performed = perform(AssertVisibleStep(element(text = "A")))

        assertThat(performed.outcome).isEqualTo(StepOutcome.Passed)
        assertThat(performed.evidence).isEqualTo(StepEvidence(SEEN, waitedMs = 120, notFoundReason = null))
    }

    @Test
    fun `a passed absence check's evidence says that nothing matched`() {
        val gone = selector(id = "spinner").absent(2000)
        device.waitAnswers = { asked ->
            val nothingMatched = Resolution.Absent(SearchedSurface.WHOLE_SCREEN, SelectorEvidence(asked.selector, matched = 0))
            lastLook(asked, REACHED, nothingMatched, waitedMs = 40)
        }

        val performed = perform(AssertNotVisibleStep(gone))

        assertThat(performed.outcome).isEqualTo(StepOutcome.Passed)
        assertThat(performed.evidence?.element).isNull()
        assertThat(performed.evidence?.waitedMs).isEqualTo(40)
        assertThat(performed.evidence?.notFoundReason).contains("spinner")
    }

    @Test
    fun `a failed assertion that matched several elements says how many`() {
        device.waitAnswers = { asked -> lastLook(asked, timedOut(asked), Resolution.Ambiguous(count = 3), waitedMs = 5000) }

        val performed = perform(AssertVisibleStep(element(text = "A")))

        assertThat(performed.evidence?.element).isNull()
        assertThat(performed.evidence?.notFoundReason).contains("3")
    }

    /**
     * Two looks device-core reports no place for: a screen it could not read, and an element it found and gave
     * no bounds for. The evidence's element has to have bounds, so neither has one.
     */
    @Test
    fun `a wait that gives no bounds carries how long it waited and no element`() {
        device.waitAnswers = { asked ->
            val unread = "the screen could not be read"
            lastLook(asked, StateOutcome.Unavailable(unread), Resolution.Unavailable(unread), waitedMs = 5000)
        }
        val unreadable = perform(AssertVisibleStep(element(text = "A")))

        device.waitAnswers = { asked -> lastLook(asked, REACHED, Resolution.Resolved(ResolvedChannel.TEXT), waitedMs = 7) }
        val noBounds = perform(AssertVisibleStep(element(text = "A")))

        assertThat(unreadable.evidence).isEqualTo(StepEvidence(element = null, waitedMs = 5000, notFoundReason = null))
        assertThat(noBounds.evidence).isEqualTo(StepEvidence(element = null, waitedMs = 7, notFoundReason = null))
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

    /** device-core says where a tap at a point landed and how long it took. The step names no element, so none of it is evidence. */
    @Test
    fun `a tap at a point gives no evidence`() {
        device.pointTapAnswers = { at ->
            RecordingDevice.acted(at.toString()).copy(injectPoint = DevicePoint(x = 540, y = 600), waitedMs = 15)
        }

        val performed = perform(TapAtPointStep(point(xPercent = 50.0, yPercent = 25.0)))

        assertThat(performed.outcome).isEqualTo(StepOutcome.Passed)
        assertThat(performed.evidence).isNull()
    }

    @Test
    fun `a cancel is rethrown, never turned into a failure`() {
        device.waitAnswers = { throw CancellationException("cancelled while waiting") }
        device.tapAnswers = { throw CancellationException("cancelled while tapping") }

        assertThrows<CancellationException> { perform(AssertVisibleStep(element(text = "A"))) }
        assertThrows<CancellationException> { perform(TapOnStep(element(text = "A"))) }
    }

    private fun perform(step: DeviceStep): Performed = runBlocking { adapter.perform(step) }

    /** A display of 100 by 200 device coordinates whose screenshot is [scale] times that in pixels. */
    private fun pixelsPerDeviceCoordinate(scale: Int) {
        device.displayAnswers = { Display(width = 100, height = 200, orientation = Orientation.PORTRAIT) }
        device.screenshotAnswers = { Screenshot(PNG_1X1, ImageFormat.PNG, widthPx = 100 * scale, heightPx = 200 * scale) }
    }

    /**
     * What a wait answers when it ended as [outcome] and its last look saw [saw]. With a [box], the element is
     * there and its flags are [FLAGS]; with none, device-core measured nothing of it.
     */
    private fun lastLook(
        asked: SelectorWithState<State>,
        outcome: StateOutcome,
        saw: Resolution,
        box: Rect? = null,
        waitedMs: Long,
    ): StateEvidence {
        val nothingMeasured = RecordingDevice.reached(asked.toString())
        val seen = nothingMeasured.seen.copy(resolution = saw)
        val measured = seen.copy(actionability = FLAGS, bounds = Sourced(box, EvidenceSource.MEASURED))
        return StateEvidence(outcome, if (box == null) seen else measured, waitedMs)
    }

    private fun timedOut(asked: SelectorWithState<State>): StateOutcome =
        StateOutcome.TimedOut(AbsentVia.CAP_WHILE_QUIET, capMs = asked.withinMs)

    /** A crash that has a report, and adds how long it was asked to wait for it to [reportWaitsMs]. */
    private fun crashOf(app: AppId): Crash = object : Crash {
        override val appId = app

        override suspend fun report(timeoutMs: Long): String = REPORT.also { reportWaitsMs += timeoutMs }
    }

    private companion object {
        const val REPORT = "the platform's report of the crash"
        val JSON = ObjectMapper()

        val REACHED = StateOutcome.Reached(FoundVia.IMMEDIATE)
        val BOX = Rect(x = 10, y = 20, width = 100, height = 40)

        /** What device-core read of an element: one flag it could not measure, one it inferred, one that is false. */
        val FLAGS = Actionability(
            attached = Signal(true, EvidenceSource.MEASURED),
            visible = Signal(true, EvidenceSource.MEASURED),
            enabled = Signal(false, EvidenceSource.UNAVAILABLE),
            hittable = Signal(true, EvidenceSource.INFERRED),
            stable = Signal(false, EvidenceSource.MEASURED),
        )

        /** A button inside the first element of a screen. */
        val PAY = ScreenElement(
            text = "Pay",
            label = null,
            placeholder = null,
            id = null,
            bounds = Rect(x = 20, y = 120, width = 80, height = 40),
            insideOf = listOf(0),
            actionability = FLAGS,
        )

        /** [BOX] and [FLAGS] as a wait's evidence gives them. A wait taps nothing, so there is no tap point. */
        val SEEN = ElementEvidence(
            bounds = Bounds(x = 10, y = 20, width = 100, height = 40),
            tapPoint = null,
            attached = true,
            visible = true,
            enabled = null,
            hittable = true,
            stable = false,
        )
    }
}
