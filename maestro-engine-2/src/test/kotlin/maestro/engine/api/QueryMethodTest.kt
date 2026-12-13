package maestro.engine.api

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import maestro.Maestro
import maestro.TreeNode
import maestro.test.drivers.FakeDriver
import maestro.test.drivers.FakeLayoutElement
import maestro.test.drivers.FakeLayoutElement.Bounds
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** `query`: the elements of a screen that match, on a device that is not there. */
class QueryMethodTest {

    private val connectedWith = mutableListOf<JsonObject>()
    private val sessions = DeviceSessions { deviceId, options ->
        connectedWith += options
        val driver = FakeDriver().apply {
            setLayout(
                FakeLayoutElement().apply {
                    element { id = "search_field"; text = "Search"; bounds = Bounds(0, 0, 100, 40) }
                    element { id = "search_button"; text = "Go"; bounds = Bounds(100, 0, 140, 40) }
                    element { id = "later"; text = "Search later"; bounds = Bounds(0, 40, 140, 80) }
                }
            )
            open()
        }
        DeviceSessions.Session(Maestro(driver), "android", "emulator", deviceId, DeviceSessions.Actions())
    }

    private fun ids(params: JsonObjectBuilder.() -> Unit): List<String> =
        QueryMethod.query(sessions, buildJsonObject { put("device", "fake-1"); params() })
            .getValue("elements").jsonArray
            .map { it.jsonObject.getValue("attributes").jsonObject.getValue("resource-id").jsonPrimitive.content }

    @Test
    fun `elements are found by what they read, by what they are called, or by both`() {
        assertThat(ids { put("text", "Search.*") }).containsExactly("search_field", "later").inOrder()
        assertThat(ids { put("id", "search_.*") }).containsExactly("search_field", "search_button").inOrder()
        assertThat(ids { put("text", "Search.*"); put("id", "search_.*") }).containsExactly("search_field")
        assertThat(ids { put("text", "Nothing") }).isEmpty()
    }

    @Test
    fun `how the device is connected to is in the options`() {
        ids { put("id", "later"); putJsonObject("options") { put("apple_team_id", "TEAM") } }

        assertThat(connectedWith.single().toString()).isEqualTo("""{"apple_team_id":"TEAM"}""")
    }

    @Test
    fun `an element is its node of the hierarchy, with what the node does not say as null`() {
        val element = QueryMethod.elements(
            listOf(TreeNode(attributes = mutableMapOf("text" to "Go"), children = listOf(TreeNode()), clickable = true))
        ).jsonArray.single().jsonObject

        assertThat(element.keys).containsExactly("attributes", "children", "clickable", "enabled", "focused", "checked", "selected").inOrder()
        assertThat(element.getValue("attributes").toString()).isEqualTo("""{"text":"Go"}""")
        assertThat(element.getValue("children").jsonArray).hasSize(1)
        assertThat(element.getValue("clickable").toString()).isEqualTo("true")
        assertThat(element.getValue("enabled")).isEqualTo(JsonNull)
    }

    @Test
    fun `something to look for is required, and a device, before one is connected to`() {
        val none = DeviceSessions(connect = { _, _ -> error("not to be connected to") })

        assertThat(assertThrows<EngineApiError> { QueryMethod.query(none, buildJsonObject { put("device", "fake-1") }) }.message)
            .isEqualTo("One of `text` and `id` is required")
        assertThat(assertThrows<EngineApiError> { QueryMethod.query(none, buildJsonObject { put("text", "Go") }) }.message)
            .isEqualTo("device is required")
    }
}
