package maestro.flowexecutor.contract

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.CommandIds.FlowList
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Paths

class CommandIdsTest {

    @Test
    fun `a top-level command id is its list and index`() {
        assertThat(CommandIds.inFlow(FlowList.OnFlowStart, 0)).isEqualTo("/onFlowStart/0")
        assertThat(CommandIds.inFlow(FlowList.Commands, 0)).isEqualTo("/commands/0")
        assertThat(CommandIds.inFlow(FlowList.OnFlowComplete, 0)).isEqualTo("/onFlowComplete/0")
    }

    @Test
    fun `a subcommand id is appended to its parent's id`() {
        assertThat(CommandIds.subcommand("/commands/0", 1)).isEqualTo("/commands/0/subcommands/1")
    }

    @Test
    fun `a subflow's command id passes through the command that runs the subflow`() {
        assertThat(CommandIds.inSubflow("/commands/1", FlowList.Commands, 0)).isEqualTo("/commands/1/subflow/commands/0")
        assertThat(CommandIds.inSubflow("/commands/1", FlowList.OnFlowStart, 0)).isEqualTo("/commands/1/subflow/onFlowStart/0")
    }

    @Test
    fun `a negative index is rejected`() {
        assertThrows<IllegalArgumentException> { CommandIds.inFlow(FlowList.Commands, -1) }
        assertThrows<IllegalArgumentException> { CommandIds.subcommand("/commands/0", -1) }
        assertThrows<IllegalArgumentException> { CommandIds.inSubflow("/commands/0", FlowList.Commands, -1) }
    }

    @Test
    fun `every id CommandIds builds resolves to the command at that place`() {
        val hookOfSubflow = command(CommandIds.inSubflow("/commands/1", FlowList.OnFlowStart, 0))
        val firstOfSubflow = command(CommandIds.inSubflow("/commands/1", FlowList.Commands, 0))
        val second = command(CommandIds.subcommand("/commands/0", 1))
        val loop =
            command(CommandIds.inFlow(FlowList.Commands, 0), subcommands = listOf(command("/commands/0/subcommands/0"), second))
        val runsSubflow = command(
            CommandIds.inFlow(FlowList.Commands, 1),
            subflow = flow(onFlowStart = listOf(hookOfSubflow), commands = listOf(firstOfSubflow)),
        )
        val startHook = command(CommandIds.inFlow(FlowList.OnFlowStart, 0))
        val completeHook = command(CommandIds.inFlow(FlowList.OnFlowComplete, 0))
        val flow = flow(listOf(startHook), listOf(loop, runsSubflow), listOf(completeHook))

        for (command in listOf(startHook, loop, second, runsSubflow, firstOfSubflow, hookOfSubflow, completeHook)) {
            assertThat(flow.commandAt(command.id)).isSameInstanceAs(command)
        }
    }

    @Test
    fun `a pointer that does not lead to a command resolves to null`() {
        val flow =
            flow(commands = listOf(command("/commands/0"), command("/commands/1", subflow = flow(commands = listOf(command("x"))))))
        val notCommands = listOf(
            "",
            "/",
            "commands/0",
            "/commands",
            "/commands/",
            "/commands/2",
            "/commands/-1",
            "/commands/01",
            "/commands/x",
            "/commands/99999999999999999999",
            "/commands/0/",
            "/commands/0/subcommands/0",
            "/commands/0/subflow/commands/0",
            "/commands/1/subflow",
            "/commands/1/subflow/0",
            "/commands/1/nope/0",
            "/nope/0",
        )

        for (pointer in notCommands) {
            assertThat(flow.commandAt(pointer)).isNull()
        }
    }

    @Test
    fun `a very deep id resolves without running out of stack`() {
        val depth = 20_000
        val innermost = command("innermost")
        val outermost = (1..depth).fold(innermost) { inside, _ -> command("holds", subcommands = listOf(inside)) }
        val id = (1..depth).fold("/commands/0") { parentId, _ -> CommandIds.subcommand(parentId, 0) }

        val found = flow(commands = listOf(outermost)).commandAt(id)

        assertThat(found === innermost).isTrue()
    }

    @Test
    fun `the parent of a top-level command is null`() {
        assertThat(CommandIds.parentOf("/commands/0")).isNull()
        assertThat(CommandIds.parentOf("/onFlowStart/2")).isNull()
        assertThat(CommandIds.parentOf("/onFlowComplete/10")).isNull()
    }

    @Test
    fun `the parent of a subcommand is the command it is written inside`() {
        assertThat(CommandIds.parentOf("/commands/0/subcommands/1")).isEqualTo("/commands/0")
        assertThat(CommandIds.parentOf("/commands/0/subcommands/1/subcommands/0")).isEqualTo("/commands/0/subcommands/1")
    }

    @Test
    fun `the parent of a subflow's command is the command that runs the subflow`() {
        assertThat(CommandIds.parentOf("/commands/1/subflow/commands/0")).isEqualTo("/commands/1")
        assertThat(CommandIds.parentOf("/commands/1/subflow/onFlowStart/0")).isEqualTo("/commands/1")
        assertThat(CommandIds.parentOf("/commands/1/subflow/commands/0/subcommands/2"))
            .isEqualTo("/commands/1/subflow/commands/0")
    }

    @Test
    fun `the parent of a string that is not a command id is rejected`() {
        val notIds =
            listOf("", "/", "1", "commands/0", "/commands", "/commands/x", "/commands/0/subflow", "/commands/0/nope/0", "/a/b/commands/0")

        for (notId in notIds) {
            assertThrows<IllegalArgumentException> { CommandIds.parentOf(notId) }
        }
    }

    private fun flow(
        onFlowStart: List<CommandInfo> = emptyList(),
        commands: List<CommandInfo> = emptyList(),
        onFlowComplete: List<CommandInfo> = emptyList(),
    ) = FlowInfo("flow", emptyList(), null, emptyMap(), emptyList(), emptyList(), onFlowStart, commands, onFlowComplete)

    private fun command(id: String, subcommands: List<CommandInfo> = emptyList(), subflow: FlowInfo? = null) =
        CommandInfo(id, "tapOn", "Tap on Login", Paths.get("/ws/flow.yaml"), 1, 1, subcommands, subflow)
}
