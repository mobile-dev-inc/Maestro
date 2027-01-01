package maestro.flowexecutor.maestro3.deviceadapter

import dev.mobile.devicecore.prototype.api.AppCrashed
import dev.mobile.devicecore.prototype.api.AppUnresponsive
import dev.mobile.devicecore.prototype.api.DeviceEnvError
import dev.mobile.devicecore.prototype.api.InjectionUnavailable
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.maestro3.commands.DeviceStep
import maestro.flowexecutor.maestro3.commands.LaunchAppStep
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
import java.io.IOException
import maestro.flowexecutor.contract.AppCrashed as CrashFailure

/**
 * The failure that something device-core threw during [during] is, or null when it is nothing device-core is
 * known to throw. The caller rethrows that: it is not the device being unavailable.
 *
 * `AppCrashed` here is device-core's exception. The contract's failure of the same name is `CrashFailure`.
 */
internal fun failureOf(thrown: Throwable, during: DeviceStep): Failure? =
    when (thrown) {
        is AppCrashed -> CrashFailure(FailureCodes.APP_CRASHED, messageOf(thrown))
        is AppUnresponsive -> CrashFailure(FailureCodes.APP_UNRESPONSIVE, messageOf(thrown))
        is InjectionUnavailable -> ExpectationFailed(Maestro3FailureCodes.SCREEN_UNREADABLE, messageOf(thrown))
        is NotImplementedError -> FlowInvalid(Maestro3FailureCodes.COMMAND_UNSUPPORTED, messageOf(thrown))
        is DeviceEnvError -> environmentFailure(thrown, during)
        is IOException -> DeviceUnavailable(FailureCodes.DEVICE_UNAVAILABLE, messageOf(thrown))
        else -> null
    }

private fun environmentFailure(error: DeviceEnvError, during: DeviceStep): Failure =
    when (error) {
        is DeviceEnvError.UnsupportedOnTarget -> FlowInvalid(Maestro3FailureCodes.COMMAND_UNSUPPORTED, messageOf(error))
        is DeviceEnvError.TransportFailure ->
            DeviceUnavailable(Maestro3FailureCodes.DEVICE_TRANSPORT_FAILED, messageOf(error))
        is DeviceEnvError.OperationFailed ->
            if (during is LaunchAppStep) {
                // As in 2.x, so that a wrong app id is not retried as infrastructure.
                ExpectationFailed(Maestro3FailureCodes.APP_LAUNCH_FAILED, messageOf(error))
            } else {
                DeviceUnavailable(FailureCodes.DEVICE_UNAVAILABLE, messageOf(error))
            }
    }

private fun messageOf(thrown: Throwable): String = thrown.message ?: thrown.javaClass.simpleName
