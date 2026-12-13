package maestro.cli.engine

import picocli.CommandLine
import java.lang.reflect.Field

/**
 * Marks a command, or an option of one, that not every engine has: the engines named do. What is not marked
 * is asked of every engine, or is the client's own to do.
 *
 * An engine says nowhere what it supports. The client holds it, here, for the engines it is released with.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
internal annotation class EngineOnly(vararg val engines: String)

/** Turns down what an engine does not have before the engine is started. See [EngineOnly]. */
internal object EngineSupport {

    /**
     * What of the command line the user typed [engine] does not have, as a sentence for them, or null when it
     * has all of it. An option counts when the user gave it.
     */
    fun unsupported(parsed: CommandLine.ParseResult, engine: Engine): String? {
        var part: CommandLine.ParseResult? = parsed
        while (part != null) {
            unsupportedCommand(part.commandSpec().commandLine(), engine)?.let { return it }
            for (option in part.matchedOptions()) {
                val marked = (option.userObject() as? Field)?.getAnnotation(EngineOnly::class.java) ?: continue
                if (engine.name !in marked.engines) {
                    return "Option '${option.longestName()}' is not available with the ${engine.name} engine."
                }
            }
            part = if (part.hasSubcommand()) part.subcommand() else null
        }
        return null
    }

    /** The same for a command alone, whatever its arguments: null when [engine] has it. */
    fun unsupportedCommand(command: CommandLine, engine: Engine): String? {
        val marked = command.getCommand<Any>().javaClass.getAnnotation(EngineOnly::class.java) ?: return null
        if (engine.name in marked.engines) return null
        return "`${command.commandSpec.qualifiedName()}` is not available with the ${engine.name} engine."
    }
}
