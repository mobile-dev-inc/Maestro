package maestro.flowexecutor.contract

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.net.URI
import java.nio.file.Paths
import kotlin.reflect.full.primaryConstructor

class FlowOptionsTest {

    private val outputDir = Paths.get("/out")

    @Test
    fun `scriptHttpProxy defaults to null`() {
        val options = FlowOptions(env = emptyMap(), outputDir = outputDir)

        assertThat(options.scriptHttpProxy).isNull()
    }

    @Test
    fun `scriptHttpProxy is the last field, so the fields before it keep their positions`() {
        val fields = FlowOptions::class.primaryConstructor!!.parameters.map { it.name }
        assertThat(fields.last()).isEqualTo("scriptHttpProxy")

        val options = FlowOptions(emptyMap(), outputDir, 1..3, "com.example.app", true, true, true)
        assertThat(options.captureDeviceLogs).isTrue()
        assertThat(options.scriptHttpProxy).isNull()
    }

    @Test
    fun `scriptHttpProxy holds the proxy's address`() {
        val proxy = URI("http://proxy.example.com:8080")

        val options = FlowOptions(env = emptyMap(), outputDir = outputDir, scriptHttpProxy = proxy)

        assertThat(options.scriptHttpProxy).isEqualTo(proxy)
    }
}
