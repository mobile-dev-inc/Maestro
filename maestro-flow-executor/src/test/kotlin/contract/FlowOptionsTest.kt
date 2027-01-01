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
    fun `the fields are these, in this order`() {
        val fields = FlowOptions::class.primaryConstructor!!.parameters.map { it.name }
        assertThat(fields).containsExactly("env", "outputDir", "lines", "appId", "captureFullArtifacts", "scriptHttpProxy").inOrder()

        val options = FlowOptions(emptyMap(), outputDir, 1..3, "com.example.app", true)
        assertThat(options.captureFullArtifacts).isTrue()
        assertThat(options.scriptHttpProxy).isNull()
    }

    @Test
    fun `captureFullArtifacts is off unless asked for`() {
        val options = FlowOptions(env = emptyMap(), outputDir = outputDir)

        assertThat(options.captureFullArtifacts).isFalse()
    }

    @Test
    fun `scriptHttpProxy holds the proxy's address`() {
        val proxy = URI("http://proxy.example.com:8080")

        val options = FlowOptions(env = emptyMap(), outputDir = outputDir, scriptHttpProxy = proxy)

        assertThat(options.scriptHttpProxy).isEqualTo(proxy)
    }
}
