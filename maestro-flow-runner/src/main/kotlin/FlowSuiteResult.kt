package maestro.flowrunner

import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import kotlin.time.Duration

/**
 * How a suite run ended.
 *
 * @property flows one entry for each flow of the suite, in the order of [FlowSuite.flows].
 */
data class FlowSuiteResult(val flows: List<FlowResult>) {

    /**
     * Whether every flow of the suite was executed and passed. A flow that was not run means the suite did
     * not pass, and so does any verdict other than [Verdict.Passed].
     */
    val allPassed: Boolean
        get() = flows.all { it is FlowResult.Executed && it.verdict == Verdict.Passed }
}

/** What happened to one flow of a suite: it was executed, or it was not run. */
sealed interface FlowResult {

    /** The flow. */
    val flowFile: FlowFile

    /** The flow's id (see [FlowFile.id]), which is the `flowId` of its events. */
    val flowId: String get() = flowFile.id

    /**
     * The flow was executed.
     *
     * @property name the flow's name, as its [maestro.flowexecutor.contract.FlowStarted] gave it. For a flow
     * that sent none, such as one that does not load, it is the file name without its extension.
     * @property verdict how the execution ended.
     * @property failure the failure that decided the verdict. Null when the verdict is [Verdict.Passed].
     * @property duration how long the execution took, measured by the runner around the executor's call.
     */
    data class Executed(
        override val flowFile: FlowFile,
        val name: String,
        val verdict: Verdict,
        val failure: Failure?,
        val duration: Duration,
    ) : FlowResult

    /**
     * The flow was not run: an ordered flow before it did not pass and the suite does not continue on
     * failure, or the run ended before its turn.
     */
    data class NotRun(override val flowFile: FlowFile) : FlowResult
}
