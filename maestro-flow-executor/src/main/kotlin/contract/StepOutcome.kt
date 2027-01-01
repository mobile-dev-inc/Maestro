package maestro.flowexecutor.contract

/** How one step ended. [StepFinished] carries it. */
sealed interface StepOutcome {

    /** The step did what its command asked. */
    data object Passed : StepOutcome

    /**
     * The step did not execute.
     *
     * @property reason why it was skipped, in words.
     */
    data class Skipped(val reason: String) : StepOutcome

    /**
     * The step failed and the failure was absorbed, so the execution went on. What can absorb a failure is
     * each executor's to decide.
     *
     * @property failure the failure that was absorbed.
     */
    data class Warned(val failure: Failure) : StepOutcome

    /**
     * The step failed and nothing absorbed the failure.
     *
     * A step that was open when the caller cancelled the flow finishes with this outcome and a [Cancelled]
     * failure. A loop, retry or subflow step whose child failed finishes with this outcome and the child's
     * failure.
     *
     * @property failure why the step failed.
     */
    data class Failed(val failure: Failure) : StepOutcome
}
