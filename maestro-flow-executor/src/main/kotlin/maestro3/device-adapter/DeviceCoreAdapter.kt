package maestro.flowexecutor.maestro3.deviceadapter

import dev.mobile.devicecore.prototype.api.AppId
import dev.mobile.devicecore.prototype.api.Device
import dev.mobile.devicecore.prototype.api.Rect
import dev.mobile.devicecore.prototype.api.Screenshot
import dev.mobile.devicecore.prototype.api.SelectorWithState
import dev.mobile.devicecore.prototype.api.State
import kotlinx.coroutines.CancellationException
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.commands.AssertNotVisibleStep
import maestro.flowexecutor.maestro3.commands.AssertVisibleStep
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.flowexecutor.maestro3.commands.DeviceStep
import maestro.flowexecutor.maestro3.commands.InputTextStep
import maestro.flowexecutor.maestro3.commands.LaunchAppStep
import maestro.flowexecutor.maestro3.commands.TakeScreenshotStep
import maestro.flowexecutor.maestro3.commands.TapAtPointStep
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.interpreter.Performed
import maestro.flowexecutor.maestro3.interpreter.ScreenCapture
import maestro.flowexecutor.maestro3.interpreter.StepDevice

/**
 * The device port over a device-core device. It is the only code that calls device-core: it maps each step onto
 * device-core and what device-core answers onto a step outcome.
 *
 * @param device the connected device.
 * @property platform the device's platform, as whoever connected it says. A device-core device does not say.
 */
internal class DeviceCoreAdapter(private val device: Device, override val platform: DevicePlatform?) : StepDevice {

    /** Kept once it is worked out: how many pixels a device coordinate is does not change while a device is connected. */
    @Volatile
    private var pixels: Pixels? = null

    override suspend fun perform(step: DeviceStep): Performed = failureIfThrown(during = step) { performed(step) }

    /** The screenshot and the elements are taken one after the other, as device-core asks, and the display is read after both. */
    override suspend fun captureScreen(): ScreenCapture {
        val screenshot = orNull { device.screen.screenshot() }
        val read = orNull { device.screen.elements() }
        val pixels = screenshot?.let { pixelsOf(it) } ?: pixels
        return ScreenCapture(screenshotPng = screenshot?.bytes, hierarchyJson = read?.let { hierarchyJson(it, pixels) })
    }

    /** The screenshot and nothing else: the elements are not read, and neither is the display. */
    override suspend fun captureScreenshot(): ByteArray? = orNull { device.screen.screenshot() }?.bytes

    override suspend fun crash(appId: AppId): AppCrashed? =
        orNull { device.crashOrNull(appId) }?.let { crash ->
            AppCrashed(
                code = FailureCodes.APP_CRASHED,
                message = "${appId.value} crashed",
                // The app crashed whether or not its report can be read.
                detail = orNull { crash.report(CRASH_REPORT_WAIT_MS) },
            )
        }

    override suspend fun stopOpen() = Unit

    private suspend fun performed(step: DeviceStep): Performed =
        when (step) {
            is TapOnStep ->
                device.screen.tap(step.element).let { Performed(outcomeOf(it), stepEvidence(it, pixelsFor(it.actedOn))) }
            is TapAtPointStep -> Performed(outcomeOf(device.screen.tap(step.point), blocked = "The point was not tapped"))
            is InputTextStep ->
                Performed(outcomeOf(device.screen.keyboard.type(step.text), blocked = "The text was not typed"))
            is LaunchAppStep -> {
                device.launchApp(step.appId)
                Performed(StepOutcome.Passed)
            }
            is TakeScreenshotStep -> Performed(StepOutcome.Passed, screenshot = device.screen.screenshot().bytes)
            is AssertVisibleStep -> waited(step.element)
            is AssertNotVisibleStep -> waited(step.element)
        }

    /**
     * What [ask] gives, or null when device-core threw. A cancel is not that: it goes on to whoever cancelled.
     */
    private inline fun <T> orNull(ask: () -> T?): T? =
        try {
            ask()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (ignoredNotBuilt: NotImplementedError) {
            null
        } catch (ignored: Exception) {
            null
        }

    /** Waits in device-core for [element] to be in its state. There is no waiting here. */
    private suspend fun waited(element: SelectorWithState<State>): Performed =
        device.screen.waitFor(element).let {
            Performed(outcomeOf(it, waitedFor = element.state), stepEvidence(it, pixelsFor(it.seen.bounds.value)))
        }

    /**
     * What turns [box] into pixels, or null when there is no box or the conversion cannot be worked out. A step
     * has no screenshot of its own, so the first step that has a box takes one to learn its size.
     */
    private suspend fun pixelsFor(box: Rect?): Pixels? =
        box?.let { pixels ?: orNull { device.screen.screenshot() }?.let { pixelsOf(it) } }

    /**
     * What turns device coordinates into pixels of [screenshot], or null when device-core cannot say: a device
     * that has not built `display`, or a screenshot that is not the display's shape. It is not kept then, so
     * the next step asks again.
     */
    private suspend fun pixelsOf(screenshot: Screenshot): Pixels? =
        pixels ?: orNull { Pixels.of(device.screen.display(), screenshot) }?.also { pixels = it }

    private companion object {
        /** How long the crash check waits for the platform to write its report. */
        const val CRASH_REPORT_WAIT_MS = 10_000L
    }
}
