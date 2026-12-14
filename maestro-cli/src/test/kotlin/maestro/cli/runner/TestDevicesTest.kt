package maestro.cli.runner

import com.google.common.truth.Truth.assertThat
import maestro.cli.CliError
import maestro.cli.engine.EngineDevice
import maestro.cli.engine.FlowPlan
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Paths

class TestDevicesTest {

    private fun device(id: String, platform: String, connected: Boolean = true) =
        EngineDevice(id = id, name = "The $id", platform = platform, type = "emulator", connected = connected, model = "", os = "")

    private val devices = listOf(
        device("tablet", "android", connected = false),
        device("phone", "android"),
        device("iphone", "ios"),
        device("chromium", "web", connected = false),
    )

    private fun flow(name: String, url: String? = null) = FlowPlan.Flow(path = Paths.get("/flows/$name.yaml"), url = url, name = name)

    private fun choose(asked: String? = null, platform: String? = null, flows: List<FlowPlan.Flow> = listOf(flow("a"))) =
        TestDevices.choose(devices, flows, asked, platform).map { it.id }

    @Test
    fun `without a word on it, the flows run on every device that is up`() {
        assertThat(choose()).containsExactly("phone", "iphone").inOrder()
    }

    @Test
    fun `a platform narrows the devices to its own, however it is written`() {
        assertThat(choose(platform = "ios")).containsExactly("iphone")
        assertThat(choose(platform = "Android")).containsExactly("phone")
        assertThat(choose(platform = "web")).isEmpty()

        val error = assertThrows<CliError> { choose(platform = "windows") }
        assertThat(error).hasMessageThat().isEqualTo("Unknown platform: 'windows'. Must be one of: Android, iOS, Web")
    }

    @Test
    fun `the devices the user names are the ones, in the order they were named`() {
        assertThat(choose(asked = "iphone, phone")).containsExactly("iphone", "phone").inOrder()
        // A platform does not take a device back that was asked for by name.
        assertThat(choose(asked = "iphone", platform = "android")).containsExactly("iphone")
    }

    @Test
    fun `a device that is not up cannot be asked for`() {
        for (asked in listOf("tablet", "nowhere", "phone,chromium")) {
            val error = assertThrows<CliError> { choose(asked = asked) }
            assertThat(error).hasMessageThat().matches("Device (tablet|nowhere|chromium) was requested, but it is not connected.")
        }
    }

    @Test
    fun `flows for a browser run in the browser, which the first of them opens`() {
        val forBrowser = listOf(flow("a", url = "https://example.com"), flow("b", url = "https://example.com"))
        assertThat(choose(flows = forBrowser)).containsExactly("chromium")
        assertThat(choose(asked = "phone", flows = forBrowser)).containsExactly("chromium")

        // With flows of both kinds, the browser is one device among those that are up.
        val mixed = listOf(flow("a", url = "https://example.com"), flow("b"))
        assertThat(choose(flows = mixed)).containsExactly("phone", "iphone", "chromium").inOrder()
        assertThat(choose(asked = "chromium", flows = mixed)).containsExactly("chromium")
    }
}
