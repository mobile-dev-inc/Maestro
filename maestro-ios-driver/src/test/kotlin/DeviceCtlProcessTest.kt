import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import util.DeviceCtlProcess
import util.LocalIOSDevice

@EnabledOnOs(OS.LINUX, OS.MAC)
@Timeout(10)
class DeviceCtlProcessTest {

    @Test
    fun `lists and finds devices when devicectl writes large output to both streams`() {
        val command = listOf(
            "sh", "-ec", """
                dd if=/dev/zero bs=1024 count=2048 2>/dev/null
                dd if=/dev/zero bs=1024 count=2048 1>&2 2>/dev/null
                cat > "${'$'}2" <<'JSON'
                {"result":{"devices":[{
                    "identifier":"test-device",
                    "hardwareProperties":{"udid":"test-udid"},
                    "connectionProperties":{"tunnelState":"connected"}
                }]}}
                JSON
            """.trimIndent(), "devicectl",
        )
        val devices = LocalIOSDevice(DeviceCtlProcess(command))

        assertThat(devices.listDeviceViaDeviceCtl().map { it.identifier }).containsExactly("test-device")
        assertThat(devices.listDeviceViaDeviceCtl("test-udid").identifier).isEqualTo("test-device")
    }
}
