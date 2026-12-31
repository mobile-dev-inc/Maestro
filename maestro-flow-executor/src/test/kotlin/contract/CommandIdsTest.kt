package maestro.flowexecutor.contract

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CommandIdsTest {

    @Test
    fun `a top-level command id is its section and index`() {
        assertThat(CommandIds.of(CommandIds.Section.Commands, 2)).isEqualTo("commands.2")
    }

    @Test
    fun `a nested command id is appended to its parent's id`() {
        val id = CommandIds.of(CommandIds.Section.Children, 1, parentId = "commands.2/commands.0")

        assertThat(id).isEqualTo("commands.2/commands.0/children.1")
    }

    @Test
    fun `each section has its label`() {
        assertThat(CommandIds.Section.entries.associate { it.name to it.label }).containsExactly(
            "OnFlowStart", "onFlowStart",
            "Commands", "commands",
            "OnFlowComplete", "onFlowComplete",
            "Children", "children",
        )
    }

    @Test
    fun `a negative index is rejected`() {
        assertThrows<IllegalArgumentException> { CommandIds.of(CommandIds.Section.Commands, -1) }
    }
}
