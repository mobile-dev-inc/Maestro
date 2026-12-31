package maestro.cli.device

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import maestro.android.AndroidDeviceConnection
import maestro.cli.App
import maestro.cli.CliError
import maestro.cli.command.TestCommand
import maestro.cli.session.MaestroSessionManager
import maestro.device.Device
import maestro.device.DeviceService
import maestro.device.DeviceSpec
import maestro.device.Platform
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import picocli.CommandLine

class IosOnlyDeviceSelectionTest {

    private val ios = Device.Connected(
        instanceId = "ios-simulator",
        deviceSpec = DeviceSpec.Ios.DEFAULT,
        description = "iOS simulator",
        platform = Platform.IOS,
        deviceType = Device.DeviceType.SIMULATOR,
    )

    private val android = Device.Connected(
        instanceId = "emulator-5554",
        deviceSpec = DeviceSpec.Android.DEFAULT,
        description = "Android emulator",
        platform = Platform.ANDROID,
        deviceType = Device.DeviceType.EMULATOR,
    )

    @BeforeEach
    fun setUp() {
        mockkObject(DeviceService)
        mockkObject(AndroidDeviceConnection.Companion)
        every { AndroidDeviceConnection.discover(any(), any()) } returns null
        every { AndroidDeviceConnection.adbServer(any(), any()) } returns null
        every { DeviceService.listAndroidDevices(any(), any()) } returns listOf(android)
        every { DeviceService.listIOSDevices() } returns listOf(ios)
    }

    @AfterEach
    fun tearDown() = unmockkObject(DeviceService, AndroidDeviceConnection.Companion)

    @Test
    fun `picking an iOS device by id does not query Android devices`() {
        val picked = PickDeviceInteractor.pickDevice(deviceId = "ios-simulator", platform = Platform.IOS)

        assertThat(picked).isEqualTo(ios)
        verify(exactly = 0) { DeviceService.listAndroidDevices(any(), any()) }
    }

    @Test
    fun `picking the only iOS device does not query Android devices`() {
        val picked = PickDeviceInteractor.pickDevice(platform = Platform.IOS)

        assertThat(picked).isEqualTo(ios)
        verify(exactly = 0) { DeviceService.listAndroidDevices(any(), any()) }
    }

    @Test
    fun `an adb host does not make an iOS session query Android devices`() {
        val selected = MaestroSessionManager.selectDevice(
            host = "localhost",
            port = null,
            driverHostPort = null,
            deviceId = "ios-simulator",
            platform = Platform.IOS,
        )

        assertThat(selected.device).isEqualTo(ios)
        verify(exactly = 0) { DeviceService.listAndroidDevices(any(), any()) }
        verify(exactly = 0) { AndroidDeviceConnection.discover(any(), any()) }
        verify(exactly = 0) { AndroidDeviceConnection.adbServer(any(), any()) }
    }

    @Test
    fun `test command does not query Android devices for an iOS run`() {
        val command = TestCommand().apply { platform = "ios" }

        assertThat(command.listConnectedDevices(includeWeb = false)).containsExactly(ios)
        verify(exactly = 0) { DeviceService.listAndroidDevices(any(), any()) }
    }

    @Test
    fun `test command treats an empty platform as not set`() {
        val command = TestCommand().apply { platform = "" }

        assertThat(command.listConnectedDevices(includeWeb = false)).containsExactly(android, ios)
        verify(exactly = 1) { DeviceService.listAndroidDevices(any(), any()) }
    }

    @Test
    fun `test command uses the platform given before the subcommand`() {
        val root = CommandLine(App())
        root.parseArgs("--platform", "ios", "test", "flow.yaml")
        val command = root.subcommands.getValue("test").getCommand<TestCommand>()

        assertThat(command.listConnectedDevices(includeWeb = false)).containsExactly(ios)
        verify(exactly = 0) { DeviceService.listAndroidDevices(any(), any()) }
    }

    @Test
    fun `an Android device cannot be picked for an iOS run`() {
        val error = assertThrows<CliError> {
            PickDeviceInteractor.pickDevice(deviceId = "emulator-5554", platform = Platform.IOS)
        }

        assertThat(error).hasMessageThat().contains("not connected as an iOS device")
    }
}
