package maestro.drivers

import device.IOSDevice
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import maestro.KeyCode
import org.junit.jupiter.api.Test
import xcuitest.api.DeviceInfo

class IOSDriverRemoteKeyTest {

    @Test
    fun `maps Apple TV remote keys to XCTest pressButton calls`() {
        val iosDevice = mockk<IOSDevice>(relaxed = true)
        every { iosDevice.deviceInfo() } returns DeviceInfo(1920, 1080, 1920, 1080, platform = "TVOS")
        val driver = IOSDriver(iosDevice)

        driver.pressKey(KeyCode.REMOTE_UP)
        driver.pressKey(KeyCode.REMOTE_DOWN)
        driver.pressKey(KeyCode.REMOTE_LEFT)
        driver.pressKey(KeyCode.REMOTE_RIGHT)
        driver.pressKey(KeyCode.REMOTE_CENTER)
        driver.pressKey(KeyCode.REMOTE_MENU)
        driver.pressKey(KeyCode.REMOTE_PLAY_PAUSE)
        driver.pressKey(KeyCode.REMOTE_PAGE_UP)
        driver.pressKey(KeyCode.REMOTE_PAGE_DOWN)
        driver.pressKey(KeyCode.REMOTE_GUIDE)
        driver.pressKey(KeyCode.REMOTE_TV_PROVIDER)
        driver.pressKey(KeyCode.REMOTE_ONE_TWO_THREE)
        driver.pressKey(KeyCode.REMOTE_FOUR_COLORS)
        driver.pressKey(KeyCode.VOLUME_UP)
        driver.pressKey(KeyCode.VOLUME_DOWN)
        driver.pressKey(KeyCode.BACK)
        driver.pressKey(KeyCode.ESCAPE)
        driver.backPress()

        verify { iosDevice.pressButton("up") }
        verify { iosDevice.pressButton("down") }
        verify { iosDevice.pressButton("left") }
        verify { iosDevice.pressButton("right") }
        verify { iosDevice.pressButton("select") }
        verify(exactly = 4) { iosDevice.pressButton("menu") }
        verify { iosDevice.pressButton("playPause") }
        verify { iosDevice.pressButton("pageUp") }
        verify { iosDevice.pressButton("pageDown") }
        verify { iosDevice.pressButton("guide") }
        verify { iosDevice.pressButton("tvProvider") }
        verify { iosDevice.pressButton("oneTwoThree") }
        verify { iosDevice.pressButton("fourColors") }
        verify { iosDevice.pressButton("volumeUp") }
        verify { iosDevice.pressButton("volumeDown") }
    }

    @Test
    fun `forwards pressKey duration in seconds to pressButton`() {
        val iosDevice = mockk<IOSDevice>(relaxed = true)
        every { iosDevice.deviceInfo() } returns DeviceInfo(1920, 1080, 1920, 1080, platform = "TVOS")
        val driver = IOSDriver(iosDevice)

        driver.pressKey(KeyCode.REMOTE_CENTER, durationMs = 1500L)
        driver.pressKey(KeyCode.HOME, durationMs = 2000L)
        driver.pressKey(KeyCode.BACK, durationMs = 800L)

        verify { iosDevice.pressButton("select", 1.5) }
        verify { iosDevice.pressButton("home", 2.0) }
        verify { iosDevice.pressButton("menu", 0.8) }
    }

    @Test
    fun `backPress, KeyCode BACK, and KeyCode ESCAPE stay no-ops on iOS`() {
        val iosDevice = mockk<IOSDevice>(relaxed = true)
        every { iosDevice.deviceInfo() } returns DeviceInfo(1170, 2532, 390, 844, platform = "IOS")
        val driver = IOSDriver(iosDevice)

        driver.pressKey(KeyCode.BACK)
        driver.pressKey(KeyCode.ESCAPE)
        driver.backPress()

        verify(exactly = 0) { iosDevice.pressButton(any()) }
    }
}
