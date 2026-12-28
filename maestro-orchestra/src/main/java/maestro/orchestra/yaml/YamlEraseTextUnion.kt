package maestro.orchestra.yaml

import com.fasterxml.jackson.annotation.JsonCreator
import maestro.orchestra.util.NumericFields

data class YamlEraseText(
    // Any, not String, so Jackson still decodes YAML numbers (`010`, `0x10`) and leaves `${...}` as text.
    val charactersToErase: Any? = null,
    val label: String? = null,
    val optional: Boolean = false,
) {

    init {
        // A literal typo fails here, before the flow runs; `${...}` is only known at runtime.
        charactersToErase?.toString()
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
        fun parse(charactersToRemove: Int): YamlEraseText {
            return YamlEraseText(
                charactersToErase = charactersToRemove
            )
        }
    }
}
