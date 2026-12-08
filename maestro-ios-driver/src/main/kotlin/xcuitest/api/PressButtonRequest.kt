package xcuitest.api

import com.fasterxml.jackson.annotation.JsonInclude

@JsonInclude(JsonInclude.Include.NON_NULL)
data class PressButtonRequest(
    val button: String,
    val duration: Double? = null,
)
