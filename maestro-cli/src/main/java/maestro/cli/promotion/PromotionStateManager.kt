package maestro.cli.promotion

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import maestro.cli.util.EnvUtils
import java.nio.file.Path
import java.time.LocalDate
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

@JsonIgnoreProperties(ignoreUnknown = true)
data class PromotionState(
    val fasterResultsLastShown: String? = null,
    val debugLastShown: String? = null,
    val cloudCommandLastUsed: String? = null
)

/**
 * Keeps the day `maestro cloud` was last used, in the file where the Maestro 2 engine keeps when it last
 * suggested Maestro Cloud. It reads the day from there, and does not suggest the cloud to someone who has
 * just used it.
 */
class PromotionStateManager {
    private val promotionStatePath: Path = EnvUtils.xdgStateHome().resolve("promotion-state.json")

    private val JSON = jacksonObjectMapper().apply {
        registerModule(JavaTimeModule())
        enable(SerializationFeature.INDENT_OUTPUT)
    }

    fun recordCloudCommandUsage() {
        val today = LocalDate.now().toString()
        saveState(loadState().copy(cloudCommandLastUsed = today))
    }

    private fun saveState(state: PromotionState) {
        val stateJson = JSON.writeValueAsString(state)
        promotionStatePath.parent.toFile().mkdirs()
        promotionStatePath.writeText(stateJson + "\n")
    }

    private fun loadState(): PromotionState {
        return try {
            if (promotionStatePath.exists()) {
                JSON.readValue(promotionStatePath.readText())
            } else {
                PromotionState()
            }
        } catch (e: Exception) {
            PromotionState()
        }
    }
}
