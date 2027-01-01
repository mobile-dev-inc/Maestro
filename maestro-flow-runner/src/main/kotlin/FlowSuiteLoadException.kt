package maestro.flowrunner

import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.id

/**
 * Thrown when a suite cannot be made: by [FlowSuiteConfig.fromFile] for a config file that cannot be used,
 * and by [Workspace.loadFlowSuite] when the request finds no suite or a flow does not load. The message is
 * written for the person who asked for the suite, and a client can print it as it is.
 */
open class FlowSuiteLoadException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Thrown by [Workspace.loadFlowSuite] when one or more flows do not load. It holds every broken flow, not
 * only the first, so one run of a suite reports everything there is to fix.
 *
 * The problems are grouped by the flow that was being loaded. A problem in a subflow names the subflow's
 * file, so the grouping is what says which flow of the suite it breaks.
 *
 * @property diagnosticsByFlow each flow that did not load, with the problems its executor found, in the
 * order the flows were read.
 */
class InvalidFlowsException(val diagnosticsByFlow: Map<FlowFile, List<Diagnostic>>) :
    FlowSuiteLoadException(describe(diagnosticsByFlow)) {

    /** Every problem of every broken flow, as one list. */
    val diagnostics: List<Diagnostic> get() = diagnosticsByFlow.values.flatten()
}

private fun describe(diagnosticsByFlow: Map<FlowFile, List<Diagnostic>>): String {
    val flows = diagnosticsByFlow.entries.joinToString("\n") { (flowFile, diagnostics) ->
        val problems = if (diagnostics.isEmpty()) {
            listOf("  No diagnostics were given.")
        } else {
            diagnostics.map { "  ${it.file}:${it.line}${it.column?.let { column -> ":$column" }.orEmpty()}: ${it.message}" }
        }
        (listOf("${flowFile.id}:") + problems).joinToString("\n")
    }
    val count = if (diagnosticsByFlow.size == 1) "1 flow does not load" else "${diagnosticsByFlow.size} flows do not load"
    return "$count:\n$flows"
}
