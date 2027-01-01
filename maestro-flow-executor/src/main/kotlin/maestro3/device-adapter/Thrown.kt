package maestro.flowexecutor.maestro3.deviceadapter

import dev.mobile.devicecore.prototype.api.AppUnresponsive
import dev.mobile.devicecore.prototype.api.DeviceEnvError
import dev.mobile.devicecore.prototype.api.InjectionUnavailable
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.commands.AssertNotVisibleStep
import maestro.flowexecutor.maestro3.commands.AssertVisibleStep
import maestro.flowexecutor.maestro3.commands.DeviceStep
import maestro.flowexecutor.maestro3.commands.InputTextStep
import maestro.flowexecutor.maestro3.commands.LaunchAppStep
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
import maestro.flowexecutor.maestro3.commands.TakeScreenshotStep
import maestro.flowexecutor.maestro3.commands.TapAtPointStep
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.interpreter.Performed
import java.io.IOException
import dev.mobile.devicecore.prototype.api.AppCrashed as DeviceCoreAppCrashed

/**
 * What [act] gives, or the failure that what device-core threw during [during] is. Each thing device-core is
 * known to throw is caught by its own type: its four typed throws, the reserved `NotImplementedError` and a lost
 * connection. Anything else stays thrown, a cancel included: it is not the device being unavailable.
 *
 * `AppCrashed` here is the contract's failure. device-core's exception of the same name is `DeviceCoreAppCrashed`.
 */
internal inline fun failureIfThrown(during: DeviceStep, act: () -> Performed): Performed =
    try {
        act()
    } catch (crashed: DeviceCoreAppCrashed) {
        // device-core's own message tells its caller to ask the crash for the report. A flow's author cannot.
        failed(AppCrashed(FailureCodes.APP_CRASHED, "${crashed.crash.appId.value} crashed"))
    } catch (unresponsive: AppUnresponsive) {
        failed(AppCrashed(FailureCodes.APP_UNRESPONSIVE, messageOf(unresponsive)))
    } catch (unprepared: InjectionUnavailable) {
        failed(ExpectationFailed(Maestro3FailureCodes.SCREEN_UNREADABLE, messageOf(unprepared)))
    } catch (notBuilt: NotImplementedError) {
        // device-core's own message names the member of its API that is not built, which is kept as the detail.
        failed(
            FlowInvalid(
                Maestro3FailureCodes.COMMAND_UNSUPPORTED,
                "This command is not built for this platform yet",
                detail = messageOf(notBuilt),
            ),
        )
    } catch (environment: DeviceEnvError) {
        failed(environmentFailure(environment, during))
    } catch (lost: IOException) {
        failed(DeviceUnavailable(FailureCodes.DEVICE_UNAVAILABLE, messageOf(lost)))
    }

private fun failed(failure: Failure): Performed = Performed(StepOutcome.Failed(failure))

private fun environmentFailure(error: DeviceEnvError, during: DeviceStep): Failure =
    when (error) {
        is DeviceEnvError.UnsupportedOnTarget -> FlowInvalid(Maestro3FailureCodes.COMMAND_UNSUPPORTED, messageOf(error))
        is DeviceEnvError.TransportFailure ->
            DeviceUnavailable(Maestro3FailureCodes.DEVICE_TRANSPORT_FAILED, messageOf(error))
        is DeviceEnvError.OperationFailed -> operationFailure(error, during)
    }

/** What an operation that failed is. Every step is listed, so a new one has to say which of the two it is. */
private fun operationFailure(error: DeviceEnvError.OperationFailed, during: DeviceStep): Failure =
    when (during) {
        // As in 2.x, so that a wrong app id is not retried as infrastructure.
        is LaunchAppStep -> ExpectationFailed(Maestro3FailureCodes.APP_LAUNCH_FAILED, messageOf(error))
        is TapOnStep, is TapAtPointStep, is InputTextStep, is TakeScreenshotStep, is AssertVisibleStep,
        is AssertNotVisibleStep,
        -> DeviceUnavailable(FailureCodes.DEVICE_UNAVAILABLE, messageOf(error))
    }

private fun messageOf(thrown: Throwable): String = thrown.message ?: thrown.javaClass.simpleName
