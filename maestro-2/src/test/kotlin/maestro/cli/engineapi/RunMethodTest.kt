package maestro.cli.engineapi

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import maestro.cli.mcp.McpMaestroSessionManager
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** What `run` turns down before it has connected to any device. */
class RunMethodTest {

    @TempDir
    lateinit var dir: Path

    private fun refused(params: JsonObject): String =
        assertThrows<EngineApiError> { RunMethod.run(McpMaestroSessionManager(), params) }.message!!

    @Test
    fun `a device is required`() {
        assertThat(refused(buildJsonObject { put("yaml", "- tapOn: x") })).isEqualTo("device is required")
    }

    @Test
    fun `something to run is required`() {
        assertThat(refused(buildJsonObject { put("device", "device-1") })).contains("is required")
    }

    @Test
    fun `files that do not exist are named`() {
        val missing = dir.resolve("missing.yaml").toString()

        val message = refused(
            buildJsonObject {
                put("device", "device-1")
                putJsonArray("files") { add(missing) }
            }
        )

        assertThat(message).isEqualTo("Files not found: $missing")
    }
}
