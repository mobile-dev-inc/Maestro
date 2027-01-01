package maestro.flowrunner

import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo

/**
 * The flows that tags select: a flow is kept when it has at least one of [includeTags], or there are none,
 * and it has none of [excludeTags]. The result keeps the order of [flowFiles], and a flow listed twice
 * there is kept twice or not at all.
 *
 * @param flowFiles the candidate flows, in the order they were found.
 * @param flows what was read of each candidate.
 * @throws FlowSuiteLoadException when no flow is kept.
 */
internal fun filterByTags(
    flowFiles: List<FlowFile>,
    flows: Map<FlowFile, FlowInfo>,
    includeTags: List<String>,
    excludeTags: List<String>,
): List<FlowFile> {
    val selected = flowFiles.filter { flowFile ->
        val tags = flows.getValue(flowFile).tags
        (includeTags.isEmpty() || tags.any(includeTags::contains)) &&
            (excludeTags.isEmpty() || !tags.any(excludeTags::contains))
    }
    if (selected.isEmpty()) {
        throw FlowSuiteLoadException(
            """
            |Include / Exclude tags did not match any Flows:
            |
            |Include Tags:
            |${toYamlListString(includeTags)}
            |
            |Exclude Tags:
            |${toYamlListString(excludeTags)}
            """.trimMargin(),
        )
    }
    return selected
}

/**
 * Splits flows into the ones an execution order names, in that order, and the rest. A name is matched
 * against [FlowInfo.name]. When two flows have the same name, the later one in [flowFiles] is the one the
 * name means.
 *
 * A flow listed twice in [flowFiles] is among the other flows twice. If the order names it, it is among the
 * ordered flows once and among the other flows not at all.
 *
 * @param flowFiles the selected flows, in the order they were found.
 * @param flows what was read of each selected flow.
 * @throws FlowSuiteLoadException when the order cannot be followed (see [flowsToRunInOrder]).
 */
internal fun order(flowFiles: List<FlowFile>, flows: Map<FlowFile, FlowInfo>, executionOrder: ExecutionOrder?): FlowSuite {
    val flowsByName = flowFiles.associateBy { flows.getValue(it).name }
    val orderedFlows = executionOrder?.let { flowsToRunInOrder(flowsByName, it.flowsOrder) } ?: emptyList()
    return FlowSuite(
        orderedFlows = orderedFlows,
        orderedFlowsContinueOnFailure = executionOrder?.continueOnFailure ?: true,
        otherFlows = flowFiles - orderedFlows.toSet(),
    )
}

/**
 * The flows an order names, in that order. What it does with a name that matches no flow depends on where
 * the name is:
 *
 * - When no name matches a flow, no flow is ordered, and that is not an error.
 * - Names are followed from the first one up to the first that matches no flow. The names after that one
 *   are dropped, including ones that do match a flow, and that is not an error either.
 * - When the first name matches no flow and a later one does, that is an error, which lists every name that
 *   matches no flow.
 * - When a name is written twice among the names followed, no flow is ordered.
 */
internal fun flowsToRunInOrder(flowsByName: Map<String, FlowFile>, flowsOrder: List<String>): List<FlowFile> {
    if (flowsOrder.isEmpty()) return emptyList()

    val orderSet = flowsOrder.toSet()

    val namesInOrder = flowsByName.keys.filter { it in orderSet }
    if (namesInOrder.isEmpty()) return emptyList()

    val result = orderSet.takeWhile { it in namesInOrder }

    return if (result.isEmpty()) {
        throw FlowSuiteLoadException(
            "Could not find flows needed for execution in order: ${(orderSet - namesInOrder.toSet()).joinToString()}",
        )
    } else if (flowsOrder.slice(result.indices) == result) {
        result.map { flowsByName.getValue(it) }
    } else {
        emptyList()
    }
}
