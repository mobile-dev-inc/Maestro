package maestro.flowexecutor.maestro3.commands

import dev.mobile.devicecore.prototype.api.ScreenPoint
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.abs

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
    override fun from(value: ScriptValue): Parsed<String> = when (value) {
        is ScriptValue.Text -> Parsed.Ok(value.value)
        is ScriptValue.Number -> Parsed.Ok(written(value.value))
        is ScriptValue.Bool, is ScriptValue.ListOf, ScriptValue.Undefined, ScriptValue.Null, is ScriptValue.Other -> Parsed.Bad("it is not text")
    }
}

/** Text with something in it, such as an app id. */
internal object NonBlankTextType : ValueType<String>("text that is not blank") {
    override fun from(value: ScriptValue): Parsed<String> = when (val text = TextType.from(value)) {
        is Parsed.Ok -> if (text.value.isBlank()) Parsed.Bad("it is blank") else text
        is Parsed.Bad -> text
    }
}

/** A whole number, from 0 to the largest an `Int` holds. A larger one is refused, not cut down to fit. */
internal object WholeNumberType : ValueType<Int>("a whole number") {
    override fun from(value: ScriptValue): Parsed<Int> = when (val whole = wholeNumber(value)) {
        is Parsed.Ok -> if (whole.value > Int.MAX_VALUE) Parsed.Bad("it is more than ${Int.MAX_VALUE}") else Parsed.Ok(whole.value.toInt())
        is Parsed.Bad -> whole
    }
}

/** A time in milliseconds: a whole number, 0 or more. */
internal object MillisType : ValueType<Long>("a number") {
    override fun from(value: ScriptValue): Parsed<Long> = wholeNumber(value)
}

/** True or false. */
internal object BoolType : ValueType<Boolean>("true or false") {
    override fun from(value: ScriptValue): Parsed<Boolean> = when (value) {
        is ScriptValue.Bool -> Parsed.Ok(value.value)
        is ScriptValue.Text -> fromText(value.value)
        is ScriptValue.Number, is ScriptValue.ListOf, ScriptValue.Undefined, ScriptValue.Null, is ScriptValue.Other -> NEITHER
    }

    private fun fromText(text: String): Parsed<Boolean> = when (text) {
        "true" -> Parsed.Ok(true)
        "false" -> Parsed.Ok(false)
        else -> NEITHER
    }

    private val NEITHER = Parsed.Bad("it is not true or false")
}

/** A percentage, written `"50%"`. The value is the number before the sign, from 0 to 100. */
internal object PercentType : ValueType<Double>("a percentage from 0% to 100%") {
    override fun from(value: ScriptValue): Parsed<Double> = when (value) {
        is ScriptValue.Text -> fromText(value.value)
        is ScriptValue.Number -> notUsable(value.value) ?: Parsed.Bad("write \"${written(value.value)}%\"")
        is ScriptValue.Bool, is ScriptValue.ListOf, ScriptValue.Undefined, ScriptValue.Null, is ScriptValue.Other -> Parsed.Bad("it is not a percentage")
    }

    private fun fromText(text: String): Parsed<Double> {
        val percent = text.takeIf { it.endsWith(SIGN) }?.let { plainNumber(ScriptValue.Text(it.removeSuffix(SIGN))) }
        return when {
            percent == null -> Parsed.Bad("it is not a percentage")
            percent < 0.0 || percent > FULL -> Parsed.Bad("it is not from 0% to 100%")
            else -> Parsed.Ok(percent)
        }
    }

    private const val SIGN = "%"
    private const val FULL = 100.0
}

/** A point on the screen: a list of two percentages. */
internal object PointType : ValueType<ScreenPoint>("a point") {
    override fun from(value: ScriptValue): Parsed<ScreenPoint> =
        if (value is ScriptValue.ListOf && value.items.size == 2) {
            across(PercentType.from(value.items.first()), PercentType.from(value.items.last()))
        } else {
            Parsed.Bad("it is not a list of two percentages")
        }

    private fun across(x: Parsed<Double>, y: Parsed<Double>): Parsed<ScreenPoint> = when (x) {
        is Parsed.Bad -> x
        is Parsed.Ok -> when (y) {
            is Parsed.Bad -> y
            is Parsed.Ok -> Parsed.Ok(point(x.value, y.value))
        }
    }
}

/**
 * One of a fixed list of names, written in any case.
 *
 * @property names the names the field takes.
 */
internal class NamedType<E : Enum<E>>(val names: List<E>) : ValueType<E>("one of ${names.joinToString(", ")}") {
    override fun from(value: ScriptValue): Parsed<E> {
        val named = names.firstOrNull { value is ScriptValue.Text && it.name.equals(value.value, ignoreCase = true) }
        return if (named == null) Parsed.Bad("it is not $takes") else Parsed.Ok(named)
    }
}

/**
 * The message for a value that does not fit its field, for a literal and for a script's result alike. For a
 * literal: "`timeout` takes a number: it is less than 0". For a script: "`timeout` takes a number, and
 * ${TIMEOUT} gave nothing: it is not a number".
 *
 * @param key the key as written in the flow.
 * @param type what the key takes.
 * @param script the text between the braces, or null for a literal.
 * @param gave what was given.
 * @param refused what [type] said of it, or null to leave the reason out.
 */
internal fun valueInvalidMessage(key: String, type: ValueType<*>, script: String?, gave: ScriptValue, refused: Parsed.Bad? = null): String {
    val takes = "`$key` takes ${type.takes}"
    val given = if (script == null) takes else "$takes, and \${$script} gave ${kind(gave)}"
    return if (refused == null) given else "$given: ${refused.message}"
}

/** The kind of [value], in words. A script that gave `undefined` or `null` gave nothing. */
private fun kind(value: ScriptValue): String = when (value) {
    is ScriptValue.Text -> "text"
    is ScriptValue.Number -> "a number"
    is ScriptValue.Bool -> "a boolean"
    is ScriptValue.ListOf -> "a list"
    ScriptValue.Undefined, ScriptValue.Null -> "nothing"
    is ScriptValue.Other -> value.what
}

/** The number [value] is: a number, or text that is a plain decimal number. Null for anything else. */
private fun plainNumber(value: ScriptValue): Double? = when (value) {
    is ScriptValue.Number -> value.value
    is ScriptValue.Text -> value.value.takeIf { PLAIN_NUMBER.matches(it) }?.toDouble()
    is ScriptValue.Bool, is ScriptValue.ListOf, ScriptValue.Undefined, ScriptValue.Null, is ScriptValue.Other -> null
}

/**
 * Why no number type takes [number], or null when one can: JavaScript's `NaN` is not a number, and an infinity
 * is not finite. A script gives either as a number, and text of too many digits reads as an infinity.
 */
private fun notUsable(number: Double): Parsed.Bad? = when {
    number.isNaN() -> Parsed.Bad("it is not a number")
    number.isInfinite() -> Parsed.Bad("it is not finite")
    else -> null
}

/** [value] as a whole number, 0 or more. */
private fun wholeNumber(value: ScriptValue): Parsed<Long> {
    val number = plainNumber(value) ?: return Parsed.Bad("it is not a number")
    return notUsable(number) ?: when {
        number % 1.0 != 0.0 -> Parsed.Bad("it is not a whole number")
        number < 0.0 -> Parsed.Bad("it is less than 0")
        else -> Parsed.Ok(number.toLong())
    }
}

/**
 * [number] as text, the way JavaScript's `String(number)` writes it: `5` and not `5.0`, `5551234567` and not
 * `5.551234567E9`, and a fraction as the shortest text that reads back as the same number. Like JavaScript it
 * changes to an exponent from 1e21 up and below 1e-6.
 */
private fun written(number: Double): String = when {
    number.isNaN() -> "NaN"
    number.isInfinite() -> if (number > 0) "Infinity" else "-Infinity"
    number == 0.0 -> "0"
    number < 0 -> "-" + writtenPositive(-number)
    else -> writtenPositive(number)
}

private fun writtenPositive(number: Double): String {
    val shortest = shortestDecimal(number)
    val digits = shortest.unscaledValue().toString()
    // The number is 0.<digits> times ten to the power of this.
    val power = digits.length - shortest.scale()
    return when {
        power in digits.length..MOST_PLAIN_DIGITS -> digits + "0".repeat(power - digits.length)
        power in 1..MOST_PLAIN_DIGITS -> digits.substring(0, power) + "." + digits.substring(power)
        power in (1 - MOST_LEADING_ZEROS)..0 -> "0." + "0".repeat(-power) + digits
        else -> {
            val fraction = if (digits.length == 1) "" else "." + digits.substring(1)
            val sign = if (power > 0) "+" else "-"
            "${digits.first()}$fraction" + "e" + sign + abs(power - 1)
        }
    }
}

/**
 * The decimal number JavaScript writes for [number]: of those with the fewest digits that read back as the
 * same number, the closest to it, and of two equally close the one whose last digit is even. At each length
 * the candidates are the exact value cut off and the next one up. Rounding to the nearer alone misses a power
 * of two, where the numbers below are packed twice as close as those above.
 */
private fun shortestDecimal(number: Double): BigDecimal {
    val exact = BigDecimal(number)
    val shortest = (1..MOST_DIGITS_OF_A_DOUBLE).firstNotNullOfOrNull { digits ->
        val candidates = listOf(RoundingMode.DOWN, RoundingMode.UP).map { exact.round(MathContext(digits, it)) }
        candidates.filter { it.toDouble() == number }.minWithOrNull(closestTo(exact))
    }
    return (shortest ?: exact).stripTrailingZeros()
}

/** Orders decimal numbers by how far each is from [exact], and two that are equally far with the even one first. */
private fun closestTo(exact: BigDecimal): Comparator<BigDecimal> =
    compareBy<BigDecimal> { (it - exact).abs() }.thenBy { it.unscaledValue().testBit(0) }

/** JavaScript writes a number in full up to this many digits before the decimal point. */
private const val MOST_PLAIN_DIGITS = 21

/** JavaScript writes a fraction in full up to this many places before its first digit that is not zero. */
private const val MOST_LEADING_ZEROS = 6

/** No double needs more digits than this to be told from its neighbours. */
private const val MOST_DIGITS_OF_A_DOUBLE = 17

private val PLAIN_NUMBER = Regex("""-?\d+(\.\d+)?""")
