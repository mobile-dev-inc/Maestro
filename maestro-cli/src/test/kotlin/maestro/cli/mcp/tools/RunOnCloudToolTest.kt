package maestro.cli.mcp.tools

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import maestro.cli.cloud.UploadPreparer
import org.junit.jupiter.api.Test
import java.nio.file.Path

class RunOnCloudToolTest {

    // Priority is checked before auth and before the files are resolved, so these never reach the network,
    // nor the engine.
    private fun handle(priority: JsonElement): String {
        val result = RunOnCloudTool.handle(
            buildJsonObject {
                put("app_file", "missing.apk")
                put("flows", "missing.yaml")
                put("project_id", "proj_test")
                put("priority", priority)
            },
            NoEngine,
        )
        assertThat(result.isError).isTrue()
        return result.text
    }

    @Test
    fun `an unknown priority is rejected with the accepted values`() {
        assertThat(handle(JsonPrimitive("urgent"))).isEqualTo("Unknown priority 'urgent'. Use one of: low, normal, high.")
    }

    @Test
    fun `priority in any case, or an explicit null, passes validation`() {
        listOf(JsonPrimitive("low"), JsonPrimitive("NORMAL"), JsonPrimitive("High"), JsonNull).forEach {
            assertThat(handle(it)).doesNotContain("Unknown priority")
        }
    }

    private object NoEngine : UploadPreparer {
        override fun prepare(request: UploadPreparer.Request, dir: Path) = error("the engine was asked to prepare an upload")
    }
}
