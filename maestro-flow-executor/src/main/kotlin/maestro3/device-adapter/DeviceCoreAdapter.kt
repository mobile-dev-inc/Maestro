package maestro.flowexecutor.maestro3.deviceadapter

import dev.mobile.devicecore.prototype.api.AppId
import dev.mobile.devicecore.prototype.api.Device
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.maestro3.commands.AssertNotVisibleStep
import maestro.flowexecutor.maestro3.commands.AssertVisibleStep
import maestro.flowexecutor.maestro3.commands.InputTextStep
import maestro.flowexecutor.maestro3.commands.LaunchAppStep
import maestro.flowexecutor.maestro3.commands.TakeScreenshotStep
import maestro.flowexecutor.maestro3.commands.TapAtPointStep
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.flowexecutor.maestro3.commands.DeviceStep
import maestro.flowexecutor.maestro3.interpreter.Performed
import maestro.flowexecutor.maestro3.interpreter.ScreenCapture
import maestro.flowexecutor.maestro3.interpreter.StepDevice

/**
 * The device port over a device-core device. It is the only code that calls device-core: it maps each step onto
 * device-core and what device-core answers onto a step outcome.
 *
 * Not built yet: a wait fails as "not built", nothing is captured and no crash is reported.
 *
 * @param device the connected device.
 * @property platform the device's platform, as whoever connected it says. A device-core device does not say.
 */
internal class DeviceCoreAdapter(private val device: Device, override val platform: DevicePlatform?) : StepDevice {

    override suspend fun perform(step: DeviceStep): Performed =
        when (step) {
            is TapOnStep -> Performed(outcomeOf(device.screen.tap(step.element)))
            is TapAtPointStep -> Performed(outcomeOf(device.screen.tap(step.point)))
            is InputTextStep -> Performed(outcomeOf(device.screen.keyboard.type(step.text)))
            is LaunchAppStep -> {
                device.launchApp(step.appId)
                Performed(StepOutcome.Passed)
            }
            is TakeScreenshotStep -> Performed(StepOutcome.Passed, screenshot = device.screen.screenshot().bytes)
            is AssertVisibleStep, is AssertNotVisibleStep -> NOT_BUILT
        }

    override suspend fun captureScreen(): ScreenCapture = ScreenCapture(screenshotPng = null, hierarchyJson = null)

    @Suppress("UnusedParameter") // Not built yet.
    override suspend fun crash(appId: AppId): AppCrashed? = null

    override suspend fun stopOpen() = Unit

    private companion object {
        val NOT_BUILT = Performed(StepOutcome.Failed(InternalError(FailureCodes.INTERNAL_ERROR, "not built")))
    }
}
