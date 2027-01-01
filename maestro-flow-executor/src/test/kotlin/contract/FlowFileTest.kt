package maestro.flowexecutor.contract

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Paths

class FlowFileTest {

    private val root = Paths.get("/ws")

    @Test
    fun `id is the path relative to the workspace root`() {
        val flowFile = FlowFile(path = Paths.get("/ws/flows/login.yaml"), workspaceRoot = root)

        assertThat(flowFile.id).isEqualTo("flows/login.yaml")
    }

    @Test
    fun `id normalizes dot segments`() {
        val flowFile = FlowFile(path = Paths.get("/ws/flows/../shared/a.yaml"), workspaceRoot = root)

        assertThat(flowFile.id).isEqualTo("shared/a.yaml")
    }

    @Test
    fun `id of a path outside the root is the absolute path`() {
        val outside = FlowFile(path = Paths.get("/other/a.yaml"), workspaceRoot = root)
        val escaping = FlowFile(path = Paths.get("/ws/../other/a.yaml"), workspaceRoot = root)

        assertThat(outside.id).isEqualTo("/other/a.yaml")
        assertThat(escaping.id).isEqualTo("/other/a.yaml")
    }

    @Test
    fun `creating a flow file reads nothing`() {
        val missing = Paths.get("/ws/does-not-exist/flow.yaml")
        assertThat(Files.exists(missing)).isFalse()

        val flowFile = FlowFile(path = missing, workspaceRoot = root)

        assertThat(flowFile.id).isEqualTo("does-not-exist/flow.yaml")
    }

    @Test
    fun `text defaults to null`() {
        val flowFile = FlowFile(path = Paths.get("/ws/a.yaml"), workspaceRoot = root)

        assertThat(flowFile.text).isNull()
    }
}
