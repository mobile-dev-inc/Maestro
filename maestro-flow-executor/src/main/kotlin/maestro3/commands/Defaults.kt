package maestro.flowexecutor.maestro3.commands

/** How long an element is waited for, and whether it has to stop moving, when the flow does not say. */
internal object Defaults {
    /** An element a command acts on or asserts is waited for this long. */
    const val ELEMENT_TIMEOUT_MS = 5000L

    /** An element a command acts on or asserts has to stop moving first. */
    const val ELEMENT_STABLE = true

    /** An element in a condition gets one look. */
    const val CONDITION_TIMEOUT_MS = 0L

    /** An element in a condition may still be moving. */
    const val CONDITION_STABLE = false
}
