package maestro.flowexecutor.maestro3.deviceadapter

import dev.mobile.devicecore.prototype.api.AppId
import dev.mobile.devicecore.prototype.api.Device
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.InternalError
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
 * Not built yet: every step fails as "not built", nothing is captured and no crash is reported.
 *
 * @param device the connected device.
 * @property platform the device's platform, as whoever connected it says. A device-core device does not say.
 */
@Suppress("UnusedPrivateProperty") // Not built yet. The constructor is the class's final one.
internal class DeviceCoreAdapter(private val device: Device, override val platform: DevicePlatform?) : StepDevice {

    @Suppress("UnusedParameter") // Not built yet.
    override suspend fun perform(step: DeviceStep): Performed =
        Performed(StepOutcome.Failed(InternalError(FailureCodes.INTERNAL_ERROR, "not built")))

    override suspend fun captureScreen(): ScreenCapture = ScreenCapture(screenshotPng = null, hierarchyJson = null)

    @Suppress("UnusedParameter") // Not built yet.
    override suspend fun crash(appId: AppId): AppCrashed? = null

    override suspend fun stopOpen() = Unit
}
