package maestro.flowexecutor.maestro3.commands

/**
 * The codes of the problems the loader reports that are not also the code of a failure. A problem that is one
 * of the failures an execution can end with, such as a flow that names no app, has that failure's code.
 */
internal object Maestro3DiagnosticCodes {
    /** The command is in the 3.0 syntax and is not built yet. */
    const val COMMAND_NOT_BUILT = "command_not_built"

    /** No command has that name. */
    const val COMMAND_UNKNOWN = "command_unknown"

    /** The key is in the 3.0 syntax and is not built yet. */
    const val KEY_NOT_BUILT = "key_not_built"
}
