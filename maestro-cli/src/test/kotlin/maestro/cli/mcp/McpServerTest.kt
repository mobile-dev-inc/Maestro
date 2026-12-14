package maestro.cli.mcp

import com.google.common.truth.Truth.assertThat
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApis
import org.junit.jupiter.api.Test

class McpServerTest {

    /** No tool is called here, so no engine is ever started. */
    private fun engine() = EngineApi { error("no engine is asked anything") }

    @Test
    fun `instructions fit the 2KB MCP cap`() {
        assertThat(INSTRUCTIONS.toByteArray(Charsets.UTF_8).size).isLessThan(2048)
        assertThat(INSTRUCTIONS_WITH_MAESTRO_3.toByteArray(Charsets.UTF_8).size).isLessThan(2048)
    }

    @Test
    fun `instructions reference every registered tool`() {
        val registeredTools = mcpTools(EngineApis(engine())).map { it.tool.name } - "open_maestro_viewer"

        assertThat(registeredTools).containsExactly(
            "list_devices",
            "take_screenshot",
            "run",
            "inspect_screen",
            "cheat_sheet",
            "list_cloud_devices",
            "run_on_cloud",
            "get_cloud_run_status",
            "describe_cloud_run",
        )
        registeredTools.forEach { tool ->
            assertThat(INSTRUCTIONS).contains(tool)
        }
    }

    @Test
    fun `where Maestro 3 is installed, its tools are there and the instructions say when to use them`() {
        val tools = mcpTools(EngineApis(engine(), engine()))
        val names = tools.map { it.tool.name }

        assertThat(names - mcpTools(EngineApis(engine())).map { it.tool.name }.toSet()).containsExactly("inspect_screen3", "cheat_sheet3")
        (names - "open_maestro_viewer").forEach { tool ->
            assertThat(INSTRUCTIONS_WITH_MAESTRO_3).contains("`$tool`")
        }
        assertThat(INSTRUCTIONS_WITH_MAESTRO_3).contains("`version: 3`")
        assertThat(INSTRUCTIONS_WITH_MAESTRO_3).contains("`version: 3` with inline")
        assertThat(INSTRUCTIONS).doesNotContain("Maestro 3")
    }

    @Test
    fun `run takes an engine only where there is more than one`() {
        fun run(engines: EngineApis) = mcpTools(engines).single { it.tool.name == "run" }.tool

        assertThat(run(EngineApis(engine())).inputSchema.properties?.keys).doesNotContain("version")
        assertThat(run(EngineApis(engine())).description).doesNotContain("Maestro 3")
        assertThat(run(EngineApis(engine(), engine())).inputSchema.properties?.keys).contains("version")
        assertThat(run(EngineApis(engine(), engine())).description).contains("unless `version` is 3")
    }
}
