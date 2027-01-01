package maestro.flowrunner

import maestro.flowexecutor.contract.FlowFile

/**
 * Some of a workspace's flows, in the order they run. A suite is plain data and holds resolved flow files
 * only: the globs, tags and flow names that chose them stop at [Workspace.loadFlowSuite].
 *
 * @property orderedFlows the flows that run first, one after the other, in this order.
 * @property orderedFlowsContinueOnFailure what happens to the rest of [orderedFlows] when one of them does
 * not pass. True means they still run. False means they do not. It says nothing about [otherFlows], which
 * run either way.
 * @property otherFlows the flows that run after [orderedFlows]. Nothing is promised about their order. A
 * flow may be listed twice, and it then runs twice.
 */
data class FlowSuite(
    val orderedFlows: List<FlowFile> = emptyList(),
    val orderedFlowsContinueOnFailure: Boolean = true,
    val otherFlows: List<FlowFile> = emptyList(),
) {
    /** Every flow of the suite, in the order a runner goes through them: [orderedFlows], then [otherFlows]. */
    val flows: List<FlowFile> get() = orderedFlows + otherFlows
}
