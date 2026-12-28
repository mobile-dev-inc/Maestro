package maestro.orchestra.yaml

import com.fasterxml.jackson.annotation.JsonCreator

data class YamlEraseText(
    val charactersToErase: String? = null,
    val label: String? = null,
    val optional: Boolean = false,
) {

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
