package maestro.utils.artifacts

/**
 * A path a flow supplied for a command's output cannot be used: it names no file, or it lands
 * outside the folder the bundle keeps for that command. The message is written for the flow's author.
 */
class InvalidArtifactPathException(message: String) : RuntimeException(message)
