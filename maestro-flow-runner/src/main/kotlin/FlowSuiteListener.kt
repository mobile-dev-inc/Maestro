package maestro.flowrunner

import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowListener

/**
 * Receives the events of a suite run: the events of each flow's execution, as [FlowListener] describes
 * them, and two events of the runner's own around them.
 *
 * The runner follows the rules of [FlowListener] for its own two events. Each call is awaited, in the order
 * of the listeners. A listener decides nothing: if one throws, whatever it throws, the runner logs it, the
 * other listeners still get the event, and the run goes on as if it had not thrown.
 *
 * The events of an execution come from the executor, unchanged, and the runner adds none of its own to
 * them. So a listener that needs one entry for each flow of the suite reads [SuiteFinished]: its result is
 * the suite's final word on every flow, including a flow that was not run and one whose executor broke the
 * contract by throwing, for which no [maestro.flowexecutor.contract.FlowFinished] arrives.
 */
interface FlowSuiteListener : FlowListener {

    /** The run is starting. It is the first event of a run, and no flow has executed yet. */
    suspend fun onSuiteStarted(event: SuiteStarted) = Unit

    /**
     * The run ended. It is the last event of a run, and it always fires: after every flow has run, after the
     * caller cancels the run, and when the run ends with an exception. It is sent from where a cancel cannot
     * interrupt it, so a listener may suspend in it.
     */
    suspend fun onSuiteFinished(event: SuiteFinished) = Unit
}

/**
 * A suite run is starting.
 *
 * @property flows every flow of the suite, in the order the runner goes through them.
 */
data class SuiteStarted(val flows: List<FlowFile>)

/**
 * A suite run ended.
 *
 * @property result the result [FlowSuiteRunner.run] returns, or would have returned if the run had not ended
 * with an exception.
 */
data class SuiteFinished(val result: FlowSuiteResult)
