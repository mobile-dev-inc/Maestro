package maestro.flowexecutor.contract

import maestro.utils.artifacts.ArtifactManifest

/**
 * How one execution ended. [FlowExecutor.execute] returns it, and [FlowFinished] carries the same value.
 *
 * @property verdict how the execution ended.
 * @property failure the failure that decided the verdict. Null when the verdict is [Verdict.Passed].
 * @property artifacts the manifest that `manifest.json` in [FlowOptions.outputDir] holds. It is the complete
 * list of what the execution wrote: every file in that directory, apart from `manifest.json` itself, is under
 * one of its entries.
 */
data class FlowExecutionResult(
    val verdict: Verdict,
    val failure: Failure?,
    val artifacts: ArtifactManifest,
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
