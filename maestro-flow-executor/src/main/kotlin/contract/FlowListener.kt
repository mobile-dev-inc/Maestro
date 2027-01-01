package maestro.flowexecutor.contract

/**
 * Receives the events of an execution. It has one method per event, and each does nothing unless overridden.
 *
 * The rules an executor follows when it calls a listener:
 *
 * - **Awaited, in order.** Each call finishes before the executor moves on.
 * - **Listeners decide nothing.** The methods return nothing. If one throws, the executor logs it and the
 *   verdict is unchanged.
 * - **Every event carries the flow id.**
 * - **Steps pair up.** Every [StepStarted] is followed by exactly one [StepFinished] with the same step id,
 *   including after a cancel.
 * - **Step ids increase.** The first step has the id 0, and each step after it has the next number.
 * - **Steps nest.** A step that executes inside another names it as its parent (see
 *   [StepStarted.parentStepId]).
 * - **One step each time a command executes.** A command gets one step each time it executes, with its
 *   command id. A command inside a loop gets a new step on every pass, and one inside a retry on every
 *   attempt. A pass or an attempt gets no step of its own.
 * - **A failed step does not mean a failed flow.** A step inside a retry finishes `Failed` when its command
 *   fails, even if a later attempt passes. Only the result's verdict says whether the flow failed.
 * - **Artifacts are announced.** Every file the manifest lists gets one [ArtifactWritten], once the file is
 *   complete and before [FlowFinished]. The manifest ([FlowExecutionResult.artifacts]) is the complete list.
 *   An entry that is a folder lists every file under it, and each of those files gets its own event.
 * - **A failure's screenshot is tried.** When a step finishes `Failed`, other than cancelled, or `Warned`, the
 *   executor tries to capture a screenshot, and announces the one it gets with that step's id (see
 *   [ArtifactWritten]).
 * - **A cancelled step says so.** A step that was open when the caller cancelled finishes `Failed` with a
 *   [Cancelled] failure, and no step starts after the cancel.
 * - **The manifest is on disk before the end.** `manifest.json` is complete in [FlowOptions.outputDir] before
 *   [FlowFinished] is sent.
 * - **[FlowFinished] always fires,** including after a cancel and for a flow that does not load. For a flow
 *   that does not load, [FlowStarted] does not fire.
 */
interface FlowListener {
    suspend fun onFlowStarted(event: FlowStarted) = Unit

    suspend fun onStepStarted(event: StepStarted) = Unit

    suspend fun onStepFinished(event: StepFinished) = Unit

    suspend fun onArtifactWritten(event: ArtifactWritten) = Unit

    suspend fun onFlowFinished(event: FlowFinished) = Unit
}
