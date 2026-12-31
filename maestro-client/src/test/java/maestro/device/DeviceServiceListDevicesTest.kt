package maestro.device

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

internal class DeviceServiceListDevicesTest {

    private val android = Device.Connected(
        instanceId = "emulator-5554",
        deviceSpec = DeviceSpec.Android.DEFAULT,
        description = "Android emulator",
        platform = Platform.ANDROID,
        deviceType = Device.DeviceType.EMULATOR,
    )

    private val ios = Device.Connected(
        instanceId = "ios-simulator",
        deviceSpec = DeviceSpec.Ios.DEFAULT,
        description = "iOS simulator",
        platform = Platform.IOS,
        deviceType = Device.DeviceType.SIMULATOR,
    )

    @BeforeEach
    fun setUp() {
        mockkObject(DeviceService)
        every { DeviceService.listAndroidDevices(any(), any()) } returns listOf(android)
        every { DeviceService.listIOSDevices() } returns listOf(ios)
    }

    @AfterEach
    fun tearDown() = unmockkObject(DeviceService)

    @Test
    fun `iOS platform never queries Android devices`() {
        val devices = DeviceService.listConnectedDevices(platform = Platform.IOS)

        assertThat(devices).containsExactly(ios)
        verify(exactly = 0) { DeviceService.listAndroidDevices(any(), any()) }
    }

    @Test
    fun `Android platform never queries iOS devices and keeps the adb address`() {
        val devices = DeviceService.listConnectedDevices(host = "adb-host", port = 5555, platform = Platform.ANDROID)

        assertThat(devices).containsExactly(android)
        verify(exactly = 1) { DeviceService.listAndroidDevices("adb-host", 5555) }
        verify(exactly = 0) { DeviceService.listIOSDevices() }
    }

    @Test
    fun `no platform queries both mobile platforms`() {
        val devices = DeviceService.listConnectedDevices()

        assertThat(devices).containsExactly(android, ios).inOrder()
    }

    @Test
    fun `web devices are still listed next to the requested mobile platform`() {
        val devices = DeviceService.listConnectedDevices(includeWeb = true, platform = Platform.IOS)

        assertThat(devices.map { it.platform }).containsExactly(Platform.IOS, Platform.WEB).inOrder()
        verify(exactly = 0) { DeviceService.listAndroidDevices(any(), any()) }
    }
}
