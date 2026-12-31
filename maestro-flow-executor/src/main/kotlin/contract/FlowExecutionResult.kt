package maestro.flowexecutor.contract

import java.nio.file.Path

/**
 * How one execution ended. [FlowExecutor.execute] returns it, and [FlowFinished] carries the same value.
 *
 * @property verdict how the execution ended.
 * @property failure the failure that decided the verdict. Null when the verdict is [Verdict.Passed].
 * @property outputs every file the execution wrote. This is the complete list, including the outputs
 * already announced by [OutputWritten] events.
 */
data class FlowExecutionResult(
    val verdict: Verdict,
    val failure: Failure?,
    val outputs: List<Output>,
)

/**
 * How one execution ended. The failure that decided the verdict says which one it is:
 *
 * | Verdict | Deciding failure |
 * |---|---|
 * | [Passed] | None |
 * | [Failed] | [ExpectationFailed], [AppCrashed], [FlowInvalid], [ScriptFailed] |
 * | [Errored] | [DeviceUnavailable], [InternalError] |
 * | [Cancelled] | [maestro.flowexecutor.contract.Cancelled] |
 *
 * A runner reads the verdict to decide whether to retry a flow.
 */
enum class Verdict {
    /** Every step that had to pass did. */
    Passed,

    /** The flow or the app under test is at fault. */
    Failed,

    /** The infrastructure or the executor is at fault, not the flow or the app. */
    Errored,

    /** The caller stopped the execution. */
    Cancelled,
}

/**
 * One file an execution wrote.
 *
 * @property stepId the id of the step the file belongs to, or null for a file that belongs to the whole
 * execution.
 * @property kind what the file is: one of [OutputKinds].
 * @property path where the file is.
 */
data class Output(val stepId: Int?, val kind: String, val path: Path)

/**
 * The kinds of output file, as the strings [Output.kind] and [OutputWritten.kind] carry. This is the one
 * list every executor uses, so a client handles a kind once.
 */
object OutputKinds {
    /** A picture of the screen. */
    const val SCREENSHOT = "screenshot"

    /** The view hierarchy of the screen. */
    const val HIERARCHY = "hierarchy"

    /** A screen recording. */
    const val RECORDING = "recording"

    /** The device's logs. */
    const val DEVICE_LOG = "device_log"

    /** The executor's record of the steps it executed. */
    const val STEP_RECORD = "step_record"

    /** Every kind, in the order declared above. */
    val all: List<String> = listOf(SCREENSHOT, HIERARCHY, RECORDING, DEVICE_LOG, STEP_RECORD)
}
