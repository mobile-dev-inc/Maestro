package maestro.flowexecutor.maestro2

import kotlinx.coroutines.CancellationException
import maestro.DeviceConnectionException
import maestro.MaestroException
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.Verdict
import maestro.js.JsEvaluationException
import maestro.orchestra.error.ValidationError
import java.util.IdentityHashMap

/**
 * Turns what Maestro 2 throws into the contract's failures. This is the one place an exception class is
 * read: past it, a failure is plain data.
 *
 * - [ExpectationFailed], `expectation_failed`: a command did not get what it expected of the app or the
 *   device. `AssertionFailure` and `ElementNotFound`, `UnableToLaunchApp`, `AppNotRunning`,
 *   `HideKeyboardFailure`, `UnableToCopyTextFromElement`, `DriverTimeout` and `WebViewInspectionFailure`.
 *   Also the `MaestroException`s about the machine Maestro runs on, which a flow does not normally throw:
 *   `NoRootAccess`, `UnsupportedJavaVersion`, `MissingAppleTeamId` and `IOSDeviceDriverSetupException`.
 * - [AppCrashed], `app_crashed`: `AppCrash`.
 * - [FlowInvalid], `flow_invalid`: the command cannot be executed as written. `InvalidCommand` and
 *   `InvalidNumericFieldValue`, `DestinationIsNotWritable`, `CloudApiKeyNotAvailable`, and the parser's
 *   `ValidationError`s.
 * - [ScriptFailed], `script_threw`: `JsEvaluationException`.
 * - [DeviceUnavailable], `device_unavailable`: `DeviceConnectionException` and its subclasses.
 * - [Cancelled], `cancelled`: `CancellationException`.
 * - [InternalError], `internal_error`: anything else, with the class that was thrown as the detail.
 *
 * Two codes are never produced, because Maestro 2 has nothing to tell them from: `app_unresponsive` and
 * `script_http_unreachable`. A script whose request cannot connect throws like any other script error.
 *
 * One instance serves one execution. It gives the same [Failure] object for the same exception, so a loop,
 * retry or subflow step that fails with its child's exception carries the child's failure itself.
 */
internal class Failures {

    private val known = IdentityHashMap<Throwable, Failure>()

    /**
     * The failure for [error].
     *
     * @param stepFailure for an app crash, the failure of the step the crash explains, when the crash does
     * not carry that step's exception itself.
     */
    fun of(error: Throwable, stepFailure: Failure? = null): Failure = known.getOrPut(error) {
        when (error) {
            is MaestroException -> ofMaestroException(error, stepFailure)
            is ValidationError -> FlowInvalid(FailureCodes.FLOW_INVALID, messageOf(error), error.detail)
            is JsEvaluationException -> ScriptFailed(FailureCodes.SCRIPT_THREW, messageOf(error))
            is DeviceConnectionException -> DeviceUnavailable(FailureCodes.DEVICE_UNAVAILABLE, messageOf(error))
            is CancellationException -> cancelled()
            else -> InternalError(FailureCodes.INTERNAL_ERROR, messageOf(error), error::class.qualifiedName)
        }
    }

    /**
     * `MaestroException` is sealed and this `when` has no `else`, so a new subclass does not compile until
     * someone decides what kind of failure it is.
     */
    private fun ofMaestroException(error: MaestroException, stepFailure: Failure?): Failure = when (error) {
        is MaestroException.AssertionFailure -> expectationFailed(error, error.debugMessage)
        is MaestroException.DriverTimeout -> expectationFailed(error, error.debugMessage)
        is MaestroException.HideKeyboardFailure -> expectationFailed(error, error.debugMessage)
        is MaestroException.UnableToLaunchApp,
        is MaestroException.AppNotRunning,
        is MaestroException.UnableToCopyTextFromElement,
        is MaestroException.WebViewInspectionFailure,
        -> expectationFailed(error)

        // These say the machine Maestro runs on is not set up. They are reported as a failed flow, as Maestro 2
        // reports them today, and not as an infrastructure error a runner might retry.
        is MaestroException.NoRootAccess,
        is MaestroException.UnsupportedJavaVersion,
        is MaestroException.MissingAppleTeamId,
        is MaestroException.IOSDeviceDriverSetupException,
        -> expectationFailed(error)

        // Orchestra raises the crash when the flow ends. The exception of the step that failed because of it
        // is attached as suppressed when Orchestra has it, and otherwise the caller passes that step's failure.
        is MaestroException.AppCrash -> AppCrashed(
            code = FailureCodes.APP_CRASHED,
            message = messageOf(error),
            stepFailure = error.suppressed.firstOrNull()?.let { of(it) } ?: stepFailure,
        )

        is MaestroException.InvalidCommand,
        is MaestroException.DestinationIsNotWritable,
        is MaestroException.CloudApiKeyNotAvailable,
        -> FlowInvalid(FailureCodes.FLOW_INVALID, messageOf(error))
    }

    private fun expectationFailed(error: MaestroException, detail: String? = null) =
        ExpectationFailed(FailureCodes.EXPECTATION_FAILED, messageOf(error), detail)

    /** An exception with no message is named by its class, so the failure still says something. */
    private fun messageOf(error: Throwable): String = error.message?.takeIf { it.isNotBlank() } ?: error.toString()

    companion object {
        /** The failure of an execution the caller stopped, and of every step that was open when it did. */
        fun cancelled(): Cancelled = Cancelled(FailureCodes.CANCELLED, "The execution was cancelled")

        /** The verdict a deciding failure gives, by the contract's table on [Verdict]. */
        fun verdictOf(failure: Failure?): Verdict = when (failure) {
            null -> Verdict.Passed
            is ExpectationFailed, is AppCrashed, is FlowInvalid, is ScriptFailed -> Verdict.Failed
            is DeviceUnavailable, is InternalError -> Verdict.Errored
            is Cancelled -> Verdict.Cancelled
        }
    }
}
