package maestro.flowexecutor.contract

/**
 * Why a step or an execution did not pass. The class says what kind of failure it is, and the kind decides
 * the verdict (see [Verdict]).
 *
 * A failure is plain data. It holds no exception and no file. Evidence files such as a failure screenshot
 * arrive as [ArtifactWritten] events with the failed step's id.
 */
sealed interface Failure {
    /** A stable string naming the failure: one of [FailureCodes]. A client handles a code once. */
    val code: String

    /** The failure in words, for a person to read. */
    val message: String

    /** More about the failure, when there is more to say. */
    val detail: String?
}

/** The app was not in the state the flow expected. */
data class ExpectationFailed(
    override val code: String,
    override val message: String,
    override val detail: String? = null,
) : Failure

/**
 * The app under test crashed.
 *
 * @property stepFailure the step failure this crash explains, if any.
 */
data class AppCrashed(
    override val code: String,
    override val message: String,
    override val detail: String? = null,
    val stepFailure: Failure? = null,
) : Failure

/**
 * The flow itself is wrong.
 *
 * @property diagnostics the problems found, when the flow did not load. Empty otherwise.
 */
data class FlowInvalid(
    override val code: String,
    override val message: String,
    override val detail: String? = null,
    val diagnostics: List<Diagnostic> = emptyList(),
) : Failure

/** A script threw. */
data class ScriptFailed(
    override val code: String,
    override val message: String,
    override val detail: String? = null,
) : Failure

/** The device could not be used. This is an infrastructure failure, not the flow's or the app's. */
data class DeviceUnavailable(
    override val code: String,
    override val message: String,
    override val detail: String? = null,
) : Failure

/** The caller stopped the execution. */
data class Cancelled(
    override val code: String,
    override val message: String,
    override val detail: String? = null,
) : Failure

/** A bug in the executor, or something it did not expect to be thrown. */
data class InternalError(
    override val code: String,
    override val message: String,
    override val detail: String? = null,
) : Failure

/**
 * The failure codes, as the strings [Failure.code] carries. This is the one list every executor uses, so a
 * client handles a code once.
 */
object FailureCodes {
    const val EXPECTATION_FAILED = "expectation_failed"
    const val APP_CRASHED = "app_crashed"
    const val APP_UNRESPONSIVE = "app_unresponsive"
    const val FLOW_INVALID = "flow_invalid"
    const val SCRIPT_THREW = "script_threw"
    const val SCRIPT_HTTP_UNREACHABLE = "script_http_unreachable"
    const val DEVICE_UNAVAILABLE = "device_unavailable"
    const val CANCELLED = "cancelled"
    const val INTERNAL_ERROR = "internal_error"

    /** Every code, in the order declared above. */
    val all: List<String> = listOf(
        EXPECTATION_FAILED,
        APP_CRASHED,
        APP_UNRESPONSIVE,
        FLOW_INVALID,
        SCRIPT_THREW,
        SCRIPT_HTTP_UNREACHABLE,
        DEVICE_UNAVAILABLE,
        CANCELLED,
        INTERNAL_ERROR,
    )
}
