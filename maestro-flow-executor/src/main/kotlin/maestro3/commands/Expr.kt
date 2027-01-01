package maestro.flowexecutor.maestro3.commands

import java.nio.file.Path

/**
 * A field of a command as written: a literal [T], or a script that has to give a [T]. It is the syntax doc's
 * `LiteralOrScript<T>`.
 *
 * Only the evaluator reads one. An architecture rule holds that, because the types cannot.
 */
internal sealed interface Expr<out T>

/** A value written in the flow, already checked against its field's type. */
internal data class Literal<T>(val value: T) : Expr<T>

/**
 * A field that is one `${...}` and nothing else. The script's result goes through [type] when the step is
 * evaluated.
 *
 * @property source the text between the braces.
 * @property type what the field takes.
 * @property at where the script is written.
 */
internal data class Script<T>(val source: String, val type: ValueType<T>, val at: SourceLocation) : Expr<T>

/**
 * Text with one or more `${...}` inside it.
 *
 * @property parts the text and the scripts, in the order written.
 * @property at where the text starts.
 */
internal data class TextTemplate(val parts: List<Part>, val at: SourceLocation) : Expr<String> {
    /** One piece of a template. */
    sealed interface Part {
        /** Text to keep as it is. */
        data class Text(val text: String) : Part

        /** The text between one pair of braces. */
        data class Code(val source: String) : Part
    }
}

/**
 * A place in a flow file.
 *
 * @property line counted from 1.
 * @property column counted from 1, or null when it is not known.
 */
internal data class SourceLocation(val file: Path, val line: Int, val column: Int?)

/** The lines a command takes up in a flow file, both counted from 1 and both included. */
internal data class SourceRange(val file: Path, val startLine: Int, val endLine: Int)
