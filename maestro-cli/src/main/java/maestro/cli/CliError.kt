package maestro.cli

/** An error whose message is all the user needs to be told: it is printed without a stack trace. */
class CliError(override val message: String) : RuntimeException(message)
