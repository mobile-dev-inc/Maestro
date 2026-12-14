package maestro.engine.api

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import maestro.Filters
import maestro.TreeNode
import maestro.orchestra.Orchestra
import maestro.utils.StringUtils.toRegexSafe

/**
 * `query`: the elements on a device's screen that match what is asked for.
 *
 * `text` and `id` are regular expressions, for what an element reads and for what it is called. One of them
 * is required, and an element has to match both when both are there.
 *
 * Answers `elements`, each as this engine has it: its node of the view hierarchy, with the nodes under it.
 */
internal object QueryMethod {

    fun query(sessions: DeviceSessions, params: JsonObject): JsonObject {
        val filters = listOfNotNull(
            params.string("text")?.let { Filters.textMatches(it.toRegexSafe(Orchestra.REGEX_OPTIONS)) },
            params.string("id")?.let { Filters.idMatches(it.toRegexSafe(Orchestra.REGEX_OPTIONS)) },
        )
        if (filters.isEmpty()) throw EngineApiError("One of `text` and `id` is required")

        val found = sessions.withSession(params.device(), params.options()) { session ->
            runBlocking { session.maestro.allElementsMatching(Filters.intersect(filters)) }
        }
        return buildJsonObject { put("elements", elements(found)) }
    }

    /** The nodes as JSON holds them, with what a node does not say as null. */
    internal fun elements(found: List<TreeNode>): JsonElement =
        Json.parseToJsonElement(jacksonObjectMapper().writeValueAsString(found))
}
