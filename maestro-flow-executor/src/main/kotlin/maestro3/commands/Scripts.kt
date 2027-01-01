package maestro.flowexecutor.maestro3.commands

import maestro.flowexecutor.contract.ScriptFailed

/** The part of the script port the loader may use: it checks a script and executes nothing. */
internal fun interface ScriptSyntax {
    /** What is wrong with [source] as JavaScript, or null when it parses. */
    fun syntaxError(source: String): String?
}

/**
 * The script port. The script engine implements it, and there is one per execution. It keeps no variables:
 * each call is given what the script can read, which is a [ScriptScope] and nothing of the device or the app.
 */
internal interface Scripts : ScriptSyntax, AutoCloseable {
    /**
     * Evaluates one `${...}`.
     *
     * @param source the text between the braces.
     * @param scope what the script can read. A file the script uploads is looked for from the scope's file.
     */
    fun evaluate(source: String, scope: ScriptScope): ScriptOutcome

    /**
     * Executes the text of a `runScript` file.
     *
     * @param scope what the script can read. A file the script uploads is looked for from the scope's file.
     */
    fun run(script: String, scope: ScriptScope): ScriptOutcome

    /** Ends the call that is executing now. It is called from another thread. */
    fun stop()

    /** Closing twice is safe. */
    override fun close()
}

/** How one call of a script ended. */
internal sealed interface ScriptOutcome {
    /** What the script printed with `console.log`, a line each. */
    val console: List<String>

    /** The script gave a value. */
    data class Returned(val value: ScriptValue, override val console: List<String>) : ScriptOutcome

    /** The script threw. */
    data class Threw(val failure: ScriptFailed, override val console: List<String>) : ScriptOutcome
}
