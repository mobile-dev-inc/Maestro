package maestro.flowexecutor.maestro3.interpreter

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.utils.artifacts.ArtifactKind

/**
 * The one way anything reaches a listener. Every event of an execution is sent from here, to each listener in
 * the order given, and each call is awaited before the next is made.
 *
 * Every listener hears the events in one order: each event reaches every listener before the next is sent, also
 * when a listener caused that next one. It is used by one coroutine at a time.
 *
 * A listener decides nothing: the type of what one throws is written to the log, without its message, which can
 * repeat a step's description, and the event goes on to the next listener.
 * An event that has started to be sent reaches every listener, also when the execution is cancelled meanwhile.
 * So a listener that never returns holds the execution, whatever cap it is inside: a call to one is never cut off.
 *
 * An `Error` a listener throws is not the listener's to lose: the event still reaches the listeners after it,
 * and the first `Error` is then thrown on to whoever sent the event.
 *
 * @param flowId the id every event carries.
 * @param clock the time each event is stamped with.
 * @param log takes one line for the execution's log.
 */
internal class Events(
    val flowId: String,
    private val listeners: List<FlowListener>,
    private val clock: Clock,
    private val log: (String) -> Unit,
) {
    /** The events that are still to be sent, in the order they came. */
    private val waiting = ArrayDeque<Sending>()

    /** Whether an event is on its way to the listeners now. */
    private var sending = false

    suspend fun flowStarted(name: String, tags: List<String>, appId: String?) {
        val event = FlowStarted(flowId, name, tags, appId, clock.now())
        toEach("onFlowStarted") { it.onFlowStarted(event) }
    }

    /** @param command the command this step is an occurrence of: the event carries its name, file and first line. */
    suspend fun stepStarted(stepId: Int, parentStepId: Int?, commandId: String, command: FlowCommand, description: String) {
        val event = StepStarted(
            flowId = flowId,
            stepId = stepId,
            parentStepId = parentStepId,
            commandId = commandId,
            name = command.name,
            description = description,
            file = command.at.file,
            startLine = command.at.startLine,
            startedAt = clock.now(),
        )
        toEach("onStepStarted") { it.onStepStarted(event) }
    }

    /**
     * A listener that takes evidence is given the step's, when there is any, just before its own `StepFinished`.
     *
     * @param console what the step's scripts printed, a line each.
     */
    suspend fun stepFinished(stepId: Int, outcome: StepOutcome, evidence: StepEvidence?, console: List<String>) {
        val failure = when (outcome) {
            is StepOutcome.Failed -> outcome.failure
            is StepOutcome.Warned -> outcome.failure
            is StepOutcome.Passed, is StepOutcome.Skipped -> null
        }
        val event = StepFinished(flowId, stepId, outcome, failure, console, clock.now())
        toEach("onStepFinished") { listener ->
            if (evidence != null && listener is StepEvidenceListener) listener.onStepEvidence(flowId, stepId, evidence)
            listener.onStepFinished(event)
        }
    }

    /** @param stepId the step the file belongs to, or null when it belongs to the whole flow. */
    suspend fun artifactWritten(stepId: Int?, kind: ArtifactKind, relativePath: String) {
        val event = ArtifactWritten(flowId, stepId, kind, relativePath)
        toEach("onArtifactWritten") { it.onArtifactWritten(event) }
    }

    suspend fun flowFinished(result: FlowExecutionResult) {
        val event = FlowFinished(flowId, result, clock.now())
        toEach("onFlowFinished") { it.onFlowFinished(event) }
    }

    /**
     * Sends one event to each listener. An event a listener causes while it handles another, such as the
     * announcement of a file it wrote, waits until that other has reached every listener and is sent then,
     * before this returns to whoever sent the first.
     *
     * An `Error` a listener throws keeps none of them back: every event that is waiting is still sent, and the
     * first `Error` is thrown on once none is left. Whatever ends the sending, the next event is sent as any other.
     */
    private suspend fun toEach(method: String, call: suspend (FlowListener) -> Unit) = withContext(NonCancellable) {
        waiting += Sending(method, call)
        if (sending) return@withContext
        sending = true
        var error: Error? = null
        try {
            while (waiting.isNotEmpty()) {
                val thrown = toEach(waiting.removeFirst())
                error = error ?: thrown
            }
        } finally {
            sending = false
        }
        error?.let { throw it }
    }

    /** Sends [event] to each listener, and gives the first `Error` one of them threw, if any. */
    private suspend fun toEach(event: Sending): Error? {
        var error: Error? = null
        listeners.forEach { listener ->
            @Suppress("TooGenericExceptionCaught") // Whatever a listener throws is the listener's, and changes nothing.
            try {
                event.call(listener)
            } catch (thrown: Exception) {
                log("A listener threw from ${event.method}, which changes nothing: ${thrown.javaClass.name}")
            } catch (thrown: Error) {
                error = error ?: thrown
            }
        }
        return error
    }

    /** One event on its way to the listeners: the listener method it is sent to, and the call that sends it. */
    private class Sending(val method: String, val call: suspend (FlowListener) -> Unit)
}
