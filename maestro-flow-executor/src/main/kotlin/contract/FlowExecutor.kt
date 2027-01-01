package maestro.flowexecutor.contract

import java.nio.file.Path

/**
 * Reads and executes flows. This is the one contract every flow executor implements, and the only thing a
 * runner or a client needs to know about an executor.
 *
 * [Device] is the executor's own device type. The contract has no common device type: each executor takes
 * the one it already works with, unwrapped.
 *
 * Nothing that crosses this interface is a command object, an exception class or a device class. Flows are
 * described by [FlowInfo], executions by [FlowEvent]s and a [FlowExecutionResult].
 */
interface FlowExecutor<Device> {

    /**
     * Describes a flow without executing it. This is a full load: the flow's config, its commands, its
     * subflows and every file it depends on. It needs no device.
     *
     * Callers use it to select flows by name and tags, to show a flow's commands before they execute, to
     * collect the files a flow depends on, and to check a flow's syntax. There is no separate validation
     * method: a flow that loads returns a [FlowInfo], whose [FlowInfo.warnings] lists anything worth a mention,
     * and a flow that does not load throws.
     *
     * @throws InvalidFlowException when the flow cannot be read or loaded. The exception carries every problem
     * found, each with a file and a line. A missing subflow, script or media file is one of those problems, and
     * so is a flow file outside its workspace root.
     */
    fun readFlow(flowFile: FlowFile): FlowInfo

    /**
     * Executes a flow on a device and reports what happened.
     *
     * The caller connects the device and keeps it. The executor borrows it for this one execution. The executor
     * has no time limit of its own.
     *
     * A failed execution is a result, not an exception. A flow that does not load is one too: the result's
     * verdict is [Verdict.Failed] and its failure is a [FlowInvalid] carrying the diagnostics. In that case
     * [FlowStarted] does not fire, because there is no name or app id to report, and [FlowFinished] does.
     *
     * This method throws in one case only. The caller stops an execution by cancelling the coroutine. The
     * executor then runs its teardown, sends [FlowFinished] with a [Verdict.Cancelled] result, and rethrows the
     * cancellation.
     *
     * Each listener in [listeners] receives every event, in the order of the list. See [FlowListener] for the
     * rules events follow.
     */
    suspend fun execute(
        flowFile: FlowFile,
        device: Device,
        options: FlowOptions,
        listeners: List<FlowListener>,
    ): FlowExecutionResult
}

/**
 * Thrown by [FlowExecutor.readFlow] for a flow that cannot be read or loaded. [diagnostics] holds every
 * problem found, not only the first.
 *
 * The message is built from the diagnostics: one line for each, with its file, its line, its column when it
 * has one, and its message. So a log or a test report that prints only the message still says what is wrong.
 */
class InvalidFlowException(val diagnostics: List<Diagnostic>) : Exception(describe(diagnostics))

private fun describe(diagnostics: List<Diagnostic>): String {
    if (diagnostics.isEmpty()) return "The flow does not load. No diagnostics were given."
    val lines = diagnostics.map {
        "${it.file}:${it.line}${it.column?.let { column -> ":$column" }.orEmpty()}: ${it.message}"
    }
    return "The flow does not load:\n${lines.joinToString("\n")}"
}

/**
 * One problem or remark about a flow, at a place in a file. An [InvalidFlowException] and a [FlowInvalid]
 * failure carry the problems that stop a flow from loading. [FlowInfo.warnings] carries remarks about a flow
 * that does load.
 *
 * @property code a short stable string naming the kind of problem.
 * @property message the problem in words, for a person to read.
 * @property file the file the problem is in. For a problem in a subflow, this is the subflow's file.
 * @property line the line in [file]. The first line of a file is line 1.
 * @property column the column in [line], when the executor knows it.
 */
data class Diagnostic(val code: String, val message: String, val file: Path, val line: Int, val column: Int?)
