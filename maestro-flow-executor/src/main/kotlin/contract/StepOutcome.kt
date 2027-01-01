package maestro.flowexecutor.contract

/** How one step ended. [StepFinished] carries it. */
sealed interface StepOutcome {

    /** The step did what its command asked. */
    data object Passed : StepOutcome

    /**
     * The step did not execute. A command that is skipped, such as one whose condition does not hold, gets one
     * step, which finishes with this outcome. The commands it holds get no step.
     *
     * @property reason why it was skipped, in words.
     */
    data class Skipped(val reason: String) : StepOutcome

    /**
     * The step's command failed, and the flow was told to carry on after a failure of that command (in
     * Maestro's flow syntax, a command marked optional). So the commands after it execute, and the flow can
     * still pass.
     *
     * A step that holds other steps finishes with this outcome too, when a step inside it failed and its own
     * command was told to carry on: it carries the inner step's failure. Which failures a command can be told
     * to carry on after is each executor's to decide.
     *
     * @property failure the failure that was absorbed.
     */
    data class Warned(val failure: Failure) : StepOutcome

    /**
     * The step failed and nothing absorbed the failure.
     *
     * A step that was open when the caller cancelled the flow finishes with this outcome and a [Cancelled]
     * failure. A loop, retry or subflow step that fails because a step inside it failed finishes with this
     * outcome and that step's failure, unless its own command was told to carry on after a failure: then it
     * finishes [Warned] with that failure, and the flow carries on.
     *
     * This is one step's outcome, not the flow's. A step inside a retry finishes with it when its command
     * fails, even if a later attempt passes and the retry's own step finishes [Passed]. So a `Failed` step
     * can appear in a flow whose verdict is `Passed`: only the result's verdict says whether the flow failed.
     *
     * @property failure why the step failed.
     */
    data class Failed(val failure: Failure) : StepOutcome
}
