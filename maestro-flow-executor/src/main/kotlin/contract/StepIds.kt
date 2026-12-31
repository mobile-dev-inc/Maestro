package maestro.flowexecutor.contract

/**
 * Builds step ids. A step id is `step-<n>`, where n starts at 1 and increases with each step of one
 * execution.
 */
object StepIds {

    private const val PREFIX = "step-"

    /**
     * The id of the step with this sequence number.
     *
     * @throws IllegalArgumentException when [sequence] is less than 1.
     */
    fun of(sequence: Int): String {
        require(sequence >= 1) { "A step's sequence number starts at 1, but was $sequence" }
        return "$PREFIX$sequence"
    }

    /**
     * The sequence number in a step id.
     *
     * @throws IllegalArgumentException when [stepId] is not an id that [of] makes.
     */
    fun sequenceOf(stepId: String): Int {
        val sequence = stepId.removePrefix(PREFIX).toIntOrNull()
        require(sequence != null && sequence >= 1 && of(sequence) == stepId) { "Not a step id: $stepId" }
        return sequence
    }
}
