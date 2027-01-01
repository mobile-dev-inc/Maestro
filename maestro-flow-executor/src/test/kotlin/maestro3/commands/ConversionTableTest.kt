package maestro.flowexecutor.maestro3.commands

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.mobile.devicecore.prototype.api.Ratio
import dev.mobile.devicecore.prototype.api.ScreenPoint
import maestro.flowexecutor.maestro3.commands.ScriptValue.Bool
import maestro.flowexecutor.maestro3.commands.ScriptValue.ListOf
import maestro.flowexecutor.maestro3.commands.ScriptValue.Null
import maestro.flowexecutor.maestro3.commands.ScriptValue.Number
import maestro.flowexecutor.maestro3.commands.ScriptValue.Other
import maestro.flowexecutor.maestro3.commands.ScriptValue.Text
import maestro.flowexecutor.maestro3.commands.ScriptValue.Undefined
import org.junit.jupiter.api.Test

/**
 * The one conversion table: what each value type takes from a script's result or a YAML literal, and what it
 * refuses. The rows are the syntax doc's table under "Types", plus the range each type holds.
 *
 * A case about a refusal first shows the type taking a value. A type that refused everything would otherwise
 * pass it.
 */
class ConversionTableTest {

    @Test
    fun `a number is taken from a number or from text that is a number`() {
        assertThat(MillisType.from(Number(5000.0))).isEqualTo(Parsed.Ok(5000L))
        assertThat(MillisType.from(Text("5000"))).isEqualTo(Parsed.Ok(5000L))
        assertThat(WholeNumberType.from(Number(3.0))).isEqualTo(Parsed.Ok(3))
        assertThat(WholeNumberType.from(Text("3"))).isEqualTo(Parsed.Ok(3))
    }

    @Test
    fun `a number is refused from text that is not one, a boolean, undefined and null`() {
        assertThat(MillisType.from(Number(5000.0))).isEqualTo(Parsed.Ok(5000L))

        listOf(Text("abc"), Bool(true), Undefined, Null).forEach { value ->
            assertWithMessage("a time in milliseconds from $value").that(MillisType.from(value)).isInstanceOf(Parsed.Bad::class.java)
            assertWithMessage("a whole number from $value").that(WholeNumberType.from(value)).isInstanceOf(Parsed.Bad::class.java)
        }
    }

    @Test
    fun `a whole number refuses a fraction`() {
        assertThat(WholeNumberType.from(Number(2.0))).isEqualTo(Parsed.Ok(2))

        assertThat(WholeNumberType.from(Number(2.5))).isInstanceOf(Parsed.Bad::class.java)
        assertThat(WholeNumberType.from(Text("2.5"))).isInstanceOf(Parsed.Bad::class.java)
    }

    @Test
    fun `a whole number refuses a negative number`() {
        assertThat(WholeNumberType.from(Number(0.0))).isEqualTo(Parsed.Ok(0))

        assertThat(WholeNumberType.from(Number(-1.0))).isInstanceOf(Parsed.Bad::class.java)
        assertThat(WholeNumberType.from(Text("-1"))).isInstanceOf(Parsed.Bad::class.java)
    }

    @Test
    fun `milliseconds refuse a negative number`() {
        assertThat(MillisType.from(Number(0.0))).isEqualTo(Parsed.Ok(0L))

        assertThat(MillisType.from(Number(-1.0))).isInstanceOf(Parsed.Bad::class.java)
        assertThat(MillisType.from(Text("-1"))).isInstanceOf(Parsed.Bad::class.java)
    }

    @Test
    fun `a boolean is taken from a boolean or from the text true or false`() {
        assertThat(BoolType.from(Bool(true))).isEqualTo(Parsed.Ok(true))
        assertThat(BoolType.from(Bool(false))).isEqualTo(Parsed.Ok(false))
        assertThat(BoolType.from(Text("true"))).isEqualTo(Parsed.Ok(true))
        assertThat(BoolType.from(Text("false"))).isEqualTo(Parsed.Ok(false))
    }

    @Test
    fun `a boolean is refused from other text, a number and undefined`() {
        assertThat(BoolType.from(Bool(true))).isEqualTo(Parsed.Ok(true))

        listOf(Text("yes"), Number(1.0), Undefined).forEach { value ->
            assertWithMessage("a boolean from $value").that(BoolType.from(value)).isInstanceOf(Parsed.Bad::class.java)
        }
    }

    @Test
    fun `text is taken from text or from a number, written without a trailing zero`() {
        assertThat(TextType.from(Text("a"))).isEqualTo(Parsed.Ok("a"))
        assertThat(TextType.from(Number(5.0))).isEqualTo(Parsed.Ok("5"))
        assertThat(TextType.from(Number(5.5))).isEqualTo(Parsed.Ok("5.5"))
    }

    @Test
    fun `text is refused from a boolean, undefined, null and a list`() {
        assertThat(TextType.from(Text("a"))).isEqualTo(Parsed.Ok("a"))

        listOf(Bool(true), Undefined, Null, ListOf(listOf(Text("a")))).forEach { value ->
            assertWithMessage("text from $value").that(TextType.from(value)).isInstanceOf(Parsed.Bad::class.java)
        }
    }

    @Test
    fun `text that must not be blank refuses blank text`() {
        assertThat(NonBlankTextType.from(Text("com.example"))).isEqualTo(Parsed.Ok("com.example"))

        assertThat(NonBlankTextType.from(Text("  "))).isInstanceOf(Parsed.Bad::class.java)
        assertThat(NonBlankTextType.from(Text(""))).isInstanceOf(Parsed.Bad::class.java)
    }

    @Test
    fun `a named value is taken in any case`() {
        val direction = NamedType(Direction.entries)

        assertThat(direction.from(Text("left"))).isEqualTo(Parsed.Ok(Direction.LEFT))
        assertThat(direction.from(Text("Left"))).isEqualTo(Parsed.Ok(Direction.LEFT))
        assertThat(direction.from(Text("LEFT"))).isEqualTo(Parsed.Ok(Direction.LEFT))
    }

    @Test
    fun `an unknown name is refused with a message that lists the names`() {
        val refused = NamedType(Direction.entries).from(Text("sideways"))

        assertThat(refused).isInstanceOf(Parsed.Bad::class.java)
        val message = (refused as Parsed.Bad).message.lowercase()
        assertThat(message).contains("left")
        assertThat(message).contains("right")
        assertThat(message).contains("up")
        assertThat(message).contains("down")
    }

    @Test
    fun `a point is taken from a list of two percent strings`() {
        assertThat(PointType.from(ListOf(listOf(Text("50%"), Text("50%"))))).isEqualTo(Parsed.Ok(ScreenPoint(Ratio(0.5), Ratio(0.5))))
        assertThat(PointType.from(ListOf(listOf(Text("0%"), Text("100%"))))).isEqualTo(Parsed.Ok(ScreenPoint(Ratio(0.0), Ratio(1.0))))
    }

    @Test
    fun `a point is refused from a comma string, a percent out of range and a list of three`() {
        assertThat(PointType.from(ListOf(listOf(Text("50%"), Text("50%"))))).isEqualTo(Parsed.Ok(ScreenPoint(Ratio(0.5), Ratio(0.5))))

        listOf(
            Text("50%,50%"),
            ListOf(listOf(Text("150%"), Text("50%"))),
            ListOf(listOf(Text("50%"), Text("50%"), Text("50%"))),
        ).forEach { value ->
            assertWithMessage("a point from $value").that(PointType.from(value)).isInstanceOf(Parsed.Bad::class.java)
        }
    }

    @Test
    fun `a point of bare numbers is refused with a message that says to write a percent`() {
        val refused = PointType.from(ListOf(listOf(Number(50.0), Number(50.0))))

        assertThat(refused).isInstanceOf(Parsed.Bad::class.java)
        assertThat((refused as Parsed.Bad).message).contains("\"50%\"")
    }

    @Test
    fun `the message for a bad value names the key, what it takes and the script that gave nothing`() {
        val message = valueInvalidMessage("timeout", MillisType, "SECONDS", Undefined, MillisType.from(Undefined) as Parsed.Bad).replace("`", "").lowercase()

        // The three parts the rule names, and no more: no document gives the sentence.
        assertThat(message).contains("timeout")
        assertThat(message).contains(MillisType.takes)
        assertThat(message).contains("\${seconds}")
    }

    @Test
    fun `a whole number outside the range of an Int is refused`() {
        assertThat(WholeNumberType.from(Number(2147483647.0))).isEqualTo(Parsed.Ok(Int.MAX_VALUE))
        assertThat(WholeNumberType.from(Text("2147483647"))).isEqualTo(Parsed.Ok(Int.MAX_VALUE))

        // The numbers are what a script gives, and what YAML types a run of digits as. The text is an env variable.
        listOf(Number(2147483648.0), Number(1e30), Text("2147483648"), Text("99999999999999999999")).forEach { value ->
            assertWithMessage("a whole number from $value").that(WholeNumberType.from(value)).isInstanceOf(Parsed.Bad::class.java)
        }
    }

    @Test
    fun `milliseconds refuse a fraction`() {
        assertThat(MillisType.from(Number(2.0))).isEqualTo(Parsed.Ok(2L))

        assertThat(MillisType.from(Number(2.5))).isInstanceOf(Parsed.Bad::class.java)
        assertThat(MillisType.from(Text("2.5"))).isInstanceOf(Parsed.Bad::class.java)
    }

    @Test
    fun `text that must not be blank takes a number as its text`() {
        assertThat(NonBlankTextType.from(Number(5.0))).isEqualTo(Parsed.Ok("5"))
        assertThat(NonBlankTextType.from(Number(5.5))).isEqualTo(Parsed.Ok("5.5"))
    }

    @Test
    fun `the message for a script result of the wrong kind says what the script gave`() {
        val gave = mapOf(
            Number(5.0) to "gave a number",
            Bool(true) to "gave a boolean",
            Text("abc") to "gave text",
            ListOf(listOf(Text("a"))) to "gave a list",
            Undefined to "gave nothing",
            Null to "gave nothing",
        )

        gave.forEach { (value, says) ->
            assertSays(valueInvalidMessage("point", PointType, "VALUE", value, PointType.from(value) as Parsed.Bad), says)
        }
    }

    @Test
    fun `text is a number only as digits, with a minus before and a decimal part after`() {
        assertThat(MillisType.from(Text("5000"))).isEqualTo(Parsed.Ok(5000L))
        assertThat(MillisType.from(Text("-0"))).isEqualTo(Parsed.Ok(0L))
        assertThat(MillisType.from(Text("5.0"))).isEqualTo(Parsed.Ok(5L))
        assertThat(PercentType.from(Text("12.5%"))).isEqualTo(Parsed.Ok(12.5))

        listOf("1e3", "+5", ".5", "5.", " 5", "5 ", "0x10", "").forEach { text ->
            assertWithMessage("a time in milliseconds from \"$text\"").that(MillisType.from(Text(text))).isInstanceOf(Parsed.Bad::class.java)
            assertWithMessage("a percentage from \"$text%\"").that(PercentType.from(Text("$text%"))).isInstanceOf(Parsed.Bad::class.java)
        }
    }

    @Test
    fun `a percent is from 0 to 100`() {
        assertThat(PercentType.from(Text("0%"))).isEqualTo(Parsed.Ok(0.0))
        assertThat(PercentType.from(Text("100%"))).isEqualTo(Parsed.Ok(100.0))

        listOf("100.5%", "101%", "-1%").forEach { text ->
            assertWithMessage("a percentage from \"$text\"").that(PercentType.from(Text(text))).isInstanceOf(Parsed.Bad::class.java)
        }
    }

    @Test
    fun `a number becomes text the way JavaScript prints it`() {
        assertThat(TextType.from(Number(5.0))).isEqualTo(Parsed.Ok("5"))

        val printed = mapOf(
            // A whole number has no decimal point and no exponent: a phone number, an id, a one-time code.
            12345678.0 to "12345678",
            5551234567.0 to "5551234567",
            9007199254740992.0 to "9007199254740992",
            -5551234567.0 to "-5551234567",
            -0.0 to "0",
            // A fraction is the shortest text that reads back as the same number.
            0.1 to "0.1",
            1.5 to "1.5",
            -2.25 to "-2.25",
            0.0001 to "0.0001",
            0.1 + 0.2 to "0.30000000000000004",
            // Where JavaScript itself changes to an exponent, so does this: from 1e21 up, and below 1e-6.
            1e20 to "100000000000000000000",
            1e21 to "1e+21",
            1.5e300 to "1.5e+300",
            0.000001 to "0.000001",
            0.0000001 to "1e-7",
        )

        printed.forEach { (number, text) ->
            assertWithMessage("text from the number $number").that(TextType.from(Number(number))).isEqualTo(Parsed.Ok(text))
            assertWithMessage("text that must not be blank from the number $number")
                .that(NonBlankTextType.from(Number(number))).isEqualTo(Parsed.Ok(text))
        }
    }

    @Test
    fun `the message for a refused script result carries the reason the value type gave`() {
        val reasons = listOf(
            Triple(MillisType, Number(-1.0), "less than 0"),
            Triple(MillisType, Number(2.5), "not a whole number"),
            Triple(MillisType, Text("abc"), "not a number"),
            Triple(WholeNumberType, Number(2147483648.0), "more than 2147483647"),
            Triple(NonBlankTextType, Text(" "), "blank"),
            Triple(PercentType, Text("150%"), "not from 0% to 100%"),
        )

        reasons.forEach { (type, value, reason) ->
            val refused = type.from(value)
            assertWithMessage("$value for ${type.takes}").that(refused).isInstanceOf(Parsed.Bad::class.java)

            val message = valueInvalidMessage("timeout", type, "T", value, refused as Parsed.Bad)

            assertSays(message, "timeout takes ${type.takes}")
            assertSays(message, "\${T} gave")
            assertSays(message, reason)
        }
    }

    @Test
    fun `the message for a refused literal carries the reason too`() {
        val refused = MillisType.from(Number(-1.0)) as Parsed.Bad

        val message = valueInvalidMessage("timeout", MillisType, null, Number(-1.0), refused)

        assertSays(message, "timeout takes a number")
        assertSays(message, "less than 0")
        assertThat(message).doesNotContain("gave")
    }

    @Test
    fun `a percentage without its sign is refused`() {
        assertThat(PercentType.from(Text("50%"))).isEqualTo(Parsed.Ok(50.0))

        listOf("50", "50.0", "%50").forEach { text ->
            assertWithMessage("a percentage from \"$text\"").that(PercentType.from(Text(text))).isInstanceOf(Parsed.Bad::class.java)
        }
    }

    @Test
    fun `no field takes an object or a function, and the message says which it was`() {
        assertThat(TextType.from(Text("a"))).isEqualTo(Parsed.Ok("a"))
        val types = listOf(
            TextType, NonBlankTextType, WholeNumberType, MillisType, BoolType, PercentType, PointType, NamedType(Direction.entries),
        )

        listOf(Other("an object"), Other("a function")).forEach { value ->
            types.forEach { type ->
                val refused = type.from(value)

                assertWithMessage("${type.takes} from ${value.what}").that(refused).isInstanceOf(Parsed.Bad::class.java)
                assertSays(valueInvalidMessage("key", type, "VALUE", value, refused as Parsed.Bad), "gave ${value.what}")
            }
        }
    }

    @Test
    fun `a boolean is refused from true or false written in another case`() {
        assertThat(BoolType.from(Text("true"))).isEqualTo(Parsed.Ok(true))
        assertThat(BoolType.from(Text("false"))).isEqualTo(Parsed.Ok(false))

        listOf("True", "TRUE", "False", "FALSE", " true").forEach { text ->
            assertWithMessage("a boolean from \"$text\"").that(BoolType.from(Text(text))).isInstanceOf(Parsed.Bad::class.java)
        }
    }

    @Test
    fun `a named value is refused from anything that is not text`() {
        val direction = NamedType(Direction.entries)
        assertThat(direction.from(Text("left"))).isEqualTo(Parsed.Ok(Direction.LEFT))

        listOf(Number(0.0), Bool(true), ListOf(listOf(Text("left"))), Undefined, Null, Other("an object")).forEach { value ->
            assertWithMessage("a direction from $value").that(direction.from(value)).isInstanceOf(Parsed.Bad::class.java)
        }
    }

    @Test
    fun `a point is refused for its second percentage as for its first`() {
        assertThat(PointType.from(ListOf(listOf(Text("50%"), Text("50%"))))).isEqualTo(Parsed.Ok(ScreenPoint(Ratio(0.5), Ratio(0.5))))

        listOf(Text("150%"), Text("-1%"), Text("50"), Number(50.0), Undefined).forEach { second ->
            val point = ListOf(listOf(Text("50%"), second))
            assertWithMessage("a point from $point").that(PointType.from(point)).isInstanceOf(Parsed.Bad::class.java)
        }
        val bareNumber = PointType.from(ListOf(listOf(Text("50%"), Number(50.0))))
        assertThat((bareNumber as Parsed.Bad).message).contains("\"50%\"")
    }

    @Test
    fun `NaN and Infinity are refused by every number type, with a reason that says which`() {
        assertThat(MillisType.from(Number(5000.0))).isEqualTo(Parsed.Ok(5000L))
        assertThat(WholeNumberType.from(Number(3.0))).isEqualTo(Parsed.Ok(3))
        assertThat(PercentType.from(Text("50%"))).isEqualTo(Parsed.Ok(50.0))
        val notNumbers = mapOf(
            Double.NaN to "it is not a number",
            Double.POSITIVE_INFINITY to "it is not finite",
            Double.NEGATIVE_INFINITY to "it is not finite",
        )
        val point = { number: Double -> ListOf(listOf(Text("50%"), Number(number))) }

        notNumbers.forEach { (number, reason) ->
            val refusals = mapOf(
                MillisType to MillisType.from(Number(number)),
                WholeNumberType to WholeNumberType.from(Number(number)),
                PercentType to PercentType.from(Number(number)),
                PointType to PointType.from(point(number)),
            )

            refusals.forEach { (type, refused) ->
                assertWithMessage("${type.takes} from $number").that(refused).isInstanceOf(Parsed.Bad::class.java)
                assertSays(valueInvalidMessage("key", type, "VALUE", Number(number), refused as Parsed.Bad), reason)
            }
        }
    }

    /** Text of digits that is too large for a double reads as an infinity, and is refused like one. */
    @Test
    fun `text of more digits than a number can hold is refused as not finite`() {
        assertThat(MillisType.from(Text("5000"))).isEqualTo(Parsed.Ok(5000L))
        val tooLarge = Text("9".repeat(400))

        listOf(MillisType, WholeNumberType).forEach { type ->
            val refused = type.from(tooLarge)

            assertWithMessage(type.takes).that(refused).isInstanceOf(Parsed.Bad::class.java)
            assertSays((refused as Parsed.Bad).message, "it is not finite")
        }
    }

    @Test
    fun `NaN and Infinity become the words JavaScript prints`() {
        assertThat(TextType.from(Number(5.0))).isEqualTo(Parsed.Ok("5"))

        val printed =
            mapOf(Double.NaN to "NaN", Double.POSITIVE_INFINITY to "Infinity", Double.NEGATIVE_INFINITY to "-Infinity")

        printed.forEach { (number, text) ->
            assertWithMessage("text from $number").that(TextType.from(Number(number))).isEqualTo(Parsed.Ok(text))
            assertWithMessage("text that must not be blank from $number").that(NonBlankTextType.from(Number(number))).isEqualTo(Parsed.Ok(text))
        }
    }

    /**
     * Two kinds of number where the shortest text is not the exact value rounded half up. Below a power of two
     * the next number is half as far away as the one above, so the shortest text that reads back can be the
     * further of the two candidates. And a value exactly halfway between two texts goes to the even one.
     */
    @Test
    fun `a power of two and a number halfway between two texts are printed as JavaScript prints them`() {
        assertThat(TextType.from(Number(0.1 + 0.2))).isEqualTo(Parsed.Ok("0.30000000000000004"))

        val printed = mapOf(
            Math.scalb(1.0, -1017) to "7.120236347223045e-307",
            Math.scalb(1.0, -1022) to "2.2250738585072014e-308",
            Math.scalb(1.0, 60) to "1152921504606847000",
            Math.scalb(1.0, 50) + 0.25 to "1125899906842624.2",
            Math.scalb(1.0, 51) + 0.5 to "2251799813685248.5",
            Double.MIN_VALUE to "5e-324",
            Double.MAX_VALUE to "1.7976931348623157e+308",
        )

        val written = printed.keys.associateWith { TextType.from(Number(it)) }

        assertThat(written).containsExactlyEntriesIn(printed.mapValues { (_, text) -> Parsed.Ok(text) })
    }

    /** Holds [message] to [words], ignoring case and backticks. */
    private fun assertSays(message: String, words: String) {
        assertWithMessage("the message: %s", message).that(plain(message)).contains(plain(words))
    }

    private fun plain(text: String): String = text.replace("`", "").lowercase()

    /** The names of a field that takes one of a fixed list, such as a direction. */
    private enum class Direction { LEFT, RIGHT, UP, DOWN }
}
