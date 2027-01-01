package maestro.flowexecutor.maestro3.loader

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.maestro3.executor.Maestro3FlowExecutor
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * The flows the spike executed on a real emulator and simulator, in the test resources, still load. No device is
 * needed to load one, so a change to the loader that breaks one is seen here and not at the next execution on a
 * device.
 *
 * The workspace root is the flows' own folder: the script they execute is in a folder under it.
 */
class RealDeviceFlowsTest {

    @Test
    fun `the Android real-device flow loads with nothing to report`() {
        val info = read("android.yaml")

        assertThat(info.warnings).isEmpty()
        assertThat(info.appId).isEqualTo("org.wikipedia")
        assertThat(info.name).isEqualTo("Search Wikipedia on an Android emulator")
    }

    @Test
    fun `the iOS real-device flow loads with nothing to report`() {
        val info = read("ios.yaml")

        assertThat(info.warnings).isEmpty()
        assertThat(info.appId).isEqualTo("org.wikimedia.wikipedia")
        assertThat(info.name).isEqualTo("Search Wikipedia on an iOS simulator")
    }

    private fun read(fileName: String): FlowInfo {
        val resource = javaClass.getResource("/$FOLDER/$fileName")
        assertWithMessage("the flow is missing: src/test/resources/$FOLDER/$fileName").that(resource).isNotNull()
        val flow = Path.of(checkNotNull(resource).toURI())
        return try {
            Maestro3FlowExecutor().readFlow(FlowFile(flow, flow.parent))
        } catch (invalid: InvalidFlowException) {
            throw AssertionError("$FOLDER/$fileName does not load:\n${invalid.message}", invalid)
        }
    }

    private companion object {
        const val FOLDER = "maestro3/real-device"
    }
}
