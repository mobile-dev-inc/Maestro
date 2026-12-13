package maestro.engine

class CliError(override val message: String) : RuntimeException(message)
