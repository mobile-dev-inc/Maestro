package maestro.orchestra.yaml

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.JsonDeserializer
import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import maestro.orchestra.util.NumericFields

data class YamlEraseText(
    @JsonDeserialize(using = CharactersToEraseDeserializer::class)
    val charactersToErase: String? = null,
    val label: String? = null,
    val optional: Boolean = false,
) {

    init {
        // A literal typo fails here, before the flow runs; `${...}` is only known at runtime.
        charactersToErase
            ?.takeUnless { it.contains("\${") }
            ?.let { NumericFields.parseCharactersToErase(it) }
    }

    companion object {

        @JvmStatic
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        fun parse(charactersToRemove: String): YamlEraseText {
            return YamlEraseText(
                charactersToErase = charactersToRemove
            )
        }

        // Jackson does not hand an unquoted number (`eraseText: 5`) to the String creator.
        @JvmStatic
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        fun parse(charactersToRemove: Int): YamlEraseText = parse(charactersToRemove.toString())
    }
}

/** Keeps `${...}` as text; Jackson reads every other value as an integer. */
class CharactersToEraseDeserializer : JsonDeserializer<String>() {
    override fun deserialize(parser: JsonParser, context: DeserializationContext): String? {
        if (parser.hasToken(JsonToken.VALUE_STRING) && parser.text.contains("\${")) return parser.text
        return context.readValue(parser, Int::class.javaObjectType)?.toString()
    }
}
