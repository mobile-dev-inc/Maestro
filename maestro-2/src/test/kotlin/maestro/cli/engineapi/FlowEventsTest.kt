package maestro.cli.engineapi

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import maestro.orchestra.BackPressCommand
import maestro.orchestra.MaestroCommand
import maestro.orchestra.Orchestra
import maestro.orchestra.RepeatCommand
import maestro.utils.Insight
import org.junit.jupiter.api.Test

/** What a run tells of its commands, where a run on a device that is not there does not get to it. */
class FlowEventsTest {

    private val told = mutableListOf<Pair<String, JsonObject>>()
    private val events = FlowEvents { event, data -> told += event to data }

    private val back = MaestroCommand(backPressCommand = BackPressCommand())
    private val nothingRepeated = MaestroCommand(repeatCommand = RepeatCommand(times = "2", commands = emptyList()))

    @Test
    fun `a command that runs others says so when it has none to run`() {
        events.flow("A flow", listOf(back, nothingRepeated))

        val commands = told.single().second.getValue("commands").jsonArray.map { it.jsonObject }
        assertThat(commands[0]).doesNotContainKey("commands")
        assertThat(commands[1].getValue("commands").jsonArray).isEmpty()
    }

    @Test
    fun `an insight is told of while it holds, and once more when it no longer does`() {
        events.flow("A flow", listOf(back))
        told.clear()

        events.onMetadata(back, Orchestra.CommandMetadata(insight = Insight("The screen is still moving", Insight.Level.INFO)))
        events.onMetadata(back, Orchestra.CommandMetadata())
        events.onMetadata(back, Orchestra.CommandMetadata())

        val insights = told.map { it.second["insight"]?.jsonObject }
        assertThat(insights.map { it?.getValue("level")?.jsonPrimitive?.content }).containsExactly("info", "none", null).inOrder()
        assertThat(insights.first()?.getValue("message")?.jsonPrimitive?.content).isEqualTo("The screen is still moving")
    }
}
