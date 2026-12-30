package maestro.drivers

import dadb.AdbShellResponse
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import maestro.android.AndroidDeviceConnection
import maestro.device.DeviceOrientation
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class AndroidDriverSetOrientationTest {

    private val ok: AdbShellResponse = mockk {
        every { exitCode } returns 0
        every { output } returns ""
    }

    private val connection = mockk<AndroidDeviceConnection>(relaxed = true) {
        every { shell(any()) } returns ok
    }

    @ParameterizedTest
    @CsvSource(
        "PORTRAIT, 0, 0:9.81:0",
        "LANDSCAPE_LEFT, 1, 9.81:0:0",
        "UPSIDE_DOWN, 2, 0:-9.81:0",
        "LANDSCAPE_RIGHT, 3, -9.81:0:0",
    )
    fun `sets the user rotation and holds the emulator's accelerometer the same way up`(
        orientation: DeviceOrientation,
        userRotation: Int,
        gravity: String,
    ) {
        AndroidDriver(connection).setOrientation(orientation)

        verify(exactly = 1) { connection.shell("settings put system user_rotation $userRotation") }
        verify(exactly = 1) { connection.emulatorConsole("sensor", "set", "acceleration", gravity) }
    }

    @Test
    fun `does not fail when the device has no emulator console`() {
        every { connection.emulatorConsole(*anyVararg()) } returns false

        AndroidDriver(connection).setOrientation(DeviceOrientation.LANDSCAPE_LEFT)

        verify(exactly = 1) { connection.shell("settings put system user_rotation 1") }
    }
}
