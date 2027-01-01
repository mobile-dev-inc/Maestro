package maestro.flowexecutor.maestro3.commands

import dev.mobile.devicecore.prototype.api.ScreenPoint

/** What a script, or a YAML scalar or array, can give. */
internal sealed interface ScriptValue {
    /** Text. */
    data class Text(val value: String) : ScriptValue

    /** A number. A whole number is one too. */
    data class Number(val value: Double) : ScriptValue

    /** True or false. */
    data class Bool(val value: Boolean) : ScriptValue

    /** A list, such as the two percentages of a point. */
    data class ListOf(val items: List<ScriptValue>) : ScriptValue

    /** JavaScript's `undefined`. */
    data object Undefined : ScriptValue

    /** JavaScript's `null`, and an empty YAML value. */
    data object Null : ScriptValue

    /**
     * Anything else, such as an object or a function. No field accepts one.
     *
     * @property what the kind of value, in words, for a message.
     */
    data class Other(val what: String) : ScriptValue
}

/** What a [ValueType] made of a value. */
internal sealed interface Parsed<out T> {
    /** The value fits the type. */
    data class Ok<T>(val value: T) : Parsed<T>

    /**
     * The value does not fit the type.
     *
     * @property message why, in words.
     */
    data class Bad(val message: String) : Parsed<Nothing>
}

/**
 * What a field takes. Each type has one parser, [from], which the loader calls for a literal and the evaluator
 * calls for a script's result, so a limit such as 0% to 100% holds for both.
 *
 * @property takes the type in words, as a message says it: "`timeout` takes a number".
 */
internal sealed class ValueType<T>(val takes: String) {
    /** Reads [value] as this type. Nothing is turned into text and read again. */
    abstract fun from(value: ScriptValue): Parsed<T>
}

/** Any text. */
internal object TextType : ValueType<String>("text") {
    override fun from(value: ScriptValue): Parsed<String> = Parsed.Bad(NOT_BUILT)
}

/** Text with something in it, such as an app id. */
internal object NonBlankTextType : ValueType<String>("text that is not blank") {
    override fun from(value: ScriptValue): Parsed<String> = Parsed.Bad(NOT_BUILT)
}

/** A whole number, 0 or more. */
internal object WholeNumberType : ValueType<Int>("a whole number") {
    override fun from(value: ScriptValue): Parsed<Int> = Parsed.Bad(NOT_BUILT)
}

/** A time in milliseconds: a whole number, 0 or more. */
internal object MillisType : ValueType<Long>("a number") {
    override fun from(value: ScriptValue): Parsed<Long> = Parsed.Bad(NOT_BUILT)
}

/** True or false. */
internal object BoolType : ValueType<Boolean>("true or false") {
    override fun from(value: ScriptValue): Parsed<Boolean> = Parsed.Bad(NOT_BUILT)
}

/** A percentage, written `"50%"`. */
internal object PercentType : ValueType<Double>("a percentage from 0% to 100%") {
    override fun from(value: ScriptValue): Parsed<Double> = Parsed.Bad(NOT_BUILT)
}

/** A point on the screen: a list of two percentages. */
internal object PointType : ValueType<ScreenPoint>("a point") {
    override fun from(value: ScriptValue): Parsed<ScreenPoint> = Parsed.Bad(NOT_BUILT)
}

/**
 * One of a fixed list of names, written in any case.
 *
 * @property names the names the field takes.
 */
internal class NamedType<E : Enum<E>>(val names: List<E>) : ValueType<E>("one of ${names.joinToString(", ")}") {
    override fun from(value: ScriptValue): Parsed<E> = Parsed.Bad(NOT_BUILT)
}

/**
 * The message for a value that does not fit its field. For a literal: "`timeout` takes a number". For a
 * script: "`timeout` takes a number, and ${TIMEOUT} gave nothing".
 *
 * @param key the key as written in the flow.
 * @param type what the key takes.
 * @param script the text between the braces, or null for a literal.
 * @param gave what was given.
 */
@Suppress("UnusedParameter") // Not built yet. The parameters are the function's final ones.
internal fun valueInvalidMessage(key: String, type: ValueType<*>, script: String?, gave: ScriptValue): String = NOT_BUILT

private const val NOT_BUILT = "not built"
