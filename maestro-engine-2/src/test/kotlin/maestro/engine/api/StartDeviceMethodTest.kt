package maestro.engine.api

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import maestro.engine.util.EnvUtils
import maestro.device.CPU_ARCHITECTURE
import maestro.device.Device
import maestro.device.DeviceService
import maestro.device.DeviceSpec
import maestro.device.Platform
import maestro.device.util.AndroidEnvUtils
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File

/** The `start_device` method: which device it starts, and what it answers. See [StartDeviceMethod]. */
class StartDeviceMethodTest {

    private val abi = EnvUtils.getMacOSArchitecture().value

    private val phone = Device.AvailableForLaunch(
        modelId = "Pixel_6_API_34",
        description = "Pixel_6_API_34",
        platform = Platform.ANDROID,
        deviceType = Device.DeviceType.EMULATOR,
        deviceSpec = DeviceSpec.Android(model = "pixel_6", os = "android-34"),
    )

    @BeforeEach
    fun setUp() {
        mockkObject(DeviceService)
        mockkObject(AndroidEnvUtils)
        every { DeviceService.listAvailableForLaunchDevices(any()) } returns listOf(phone)
        every { DeviceService.listConnectedDevices(any(), any(), any()) } returns listOf(up("emulator-5554"))
        every { DeviceService.startDevice(any(), any(), any()) } answers { up("emulator-5556") }
        every { DeviceService.isDeviceConnected(any(), any()) } returns null
        every { DeviceService.isDeviceAvailableToLaunch(any(), any()) } returns null
        every { DeviceService.isAndroidSystemImageInstalled(any()) } returns true
        every { DeviceService.resolveSystemImage(any(), any()) } returns null
        every { DeviceService.createAndroidDevice(any(), any(), any(), any()) } answers { firstArg() }
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(DeviceService)
        unmockkObject(AndroidEnvUtils)
    }

    private fun up(id: String) = Device.Connected(
        instanceId = id,
        description = id,
        platform = Platform.ANDROID,
        deviceType = Device.DeviceType.EMULATOR,
        deviceSpec = DeviceSpec.Android.DEFAULT,
    )

    private fun options(build: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(build)

    private fun start(device: String? = null, options: JsonObjectBuilder.() -> Unit = {}): JsonObject =
        StartDeviceMethod.start(buildJsonObject {
            device?.let { put("device", it) }
            putJsonObject("options", options)
        })

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.content

    @Test
    fun `a device that is listed is started as it is, and the answer is what it is called once it is up`() {
        val answer = start(device = "Pixel_6_API_34") { put("driver_host_port", 7010) }

        assertThat(answer.text("device_id")).isEqualTo("emulator-5556")
        // It is told apart from the devices that were up already.
        verify { DeviceService.startDevice(phone, 7010, setOf("emulator-5554")) }
        verify(exactly = 0) { DeviceService.createAndroidDevice(any(), any(), any(), any()) }
    }

    @Test
    fun `a device that is not listed is none to start`() {
        val error = assertThrows<EngineApiError> { start(device = "no-such-device") }

        assertThat(error).hasMessageThat().isEqualTo("There is no device no-such-device to start")
    }

    @Test
    fun `without a device, one like the options ask for is made and started`() {
        val answer = start { put("platform", "android"); put("device_model", "pixel_7"); put("device_os", "android-34") }

        assertThat(answer.text("device_id")).isEqualTo("emulator-5556")
        verify {
            DeviceService.createAndroidDevice(
                deviceName = "Maestro_ANDROID_pixel_7_android-34",
                device = "pixel_7",
                systemImage = "system-images;android-34;google_apis;$abi",
                force = false,
            )
        }
    }

    @Test
    fun `a system image that is not installed is answered with the command that installs it, and nothing is started`() {
        val image = "system-images;android-34;google_apis;$abi"
        every { DeviceService.isAndroidSystemImageInstalled(image) } returns false
        every { AndroidEnvUtils.requireCommandLineTools("sdkmanager") } returns File("/sdk/bin/sdkmanager")

        val missing = start { put("platform", "android"); put("device_os", "android-34") }.getValue("missing").jsonObject

        assertThat(missing.text("system_image")).isEqualTo(image)
        assertThat((missing.getValue("install") as JsonArray).map { (it as JsonPrimitive).content })
            .containsExactly(File("/sdk/bin/sdkmanager").absolutePath, image).inOrder()
        verify(exactly = 0) { DeviceService.createAndroidDevice(any(), any(), any(), any()) }
        verify(exactly = 0) { DeviceService.startDevice(any(), any(), any()) }
    }

    @Test
    fun `what goes wrong is an error with the words for it`() {
        every { DeviceService.startDevice(any(), any(), any()) } throws IllegalStateException("Unable to start device: Pixel_6_API_34")

        assertThat(assertThrows<EngineApiError> { start(device = "Pixel_6_API_34") })
            .hasMessageThat().isEqualTo("Unable to start device: Pixel_6_API_34")
        assertThat(assertThrows<EngineApiError> { start() }).hasMessageThat().isEqualTo("platform is required")
        assertThat(assertThrows<EngineApiError> { start { put("platform", "symbian") } })
            .hasMessageThat().isEqualTo("Unknown platform: 'symbian'. Must be one of: Android, iOS, Web")
    }

    // ---- the kind of device the options ask for ----

    @Test
    fun `an Android device that names no system is on the default system image`() {
        val spec = StartDeviceMethod.deviceSpec(options { put("platform", "android") }) as DeviceSpec.Android

        assertThat(spec.model).isEqualTo("pixel_6")
        assertThat(spec.systemImage).isEqualTo("system-images;android-33;google_apis;$abi")
    }

    @Test
    fun `a whole system image is taken as it is, and says which system it is`() {
        val spec = StartDeviceMethod.deviceSpec(options {
            put("platform", "android")
            put("device_os", "system-images;android-34;google_apis_playstore;$abi")
        }) as DeviceSpec.Android

        assertThat(spec.os).isEqualTo("android-34")
        assertThat(spec.systemImage).isEqualTo("system-images;android-34;google_apis_playstore;$abi")
    }

    @Test
    fun `a whole system image for another architecture than this machine's is turned down`() {
        // The architecture is always this machine's, so an image for another fails the spec's own check
        // rather than starting an emulator that cannot run it.
        val other = if (EnvUtils.getMacOSArchitecture() == CPU_ARCHITECTURE.ARM64) "x86_64" else "arm64-v8a"

        assertThrows<IllegalArgumentException> {
            StartDeviceMethod.deviceSpec(options {
                put("platform", "android")
                put("device_os", "system-images;android-34;google_apis;$other")
            })
        }
    }

    @Test
    fun `the system may still be asked for by its number alone, and a locale by its code`() {
        val android = StartDeviceMethod.deviceSpec(options { put("platform", "android"); put("os_version", "34"); put("device_locale", "de_DE") })
        val ios = StartDeviceMethod.deviceSpec(options { put("platform", "ios"); put("os_version", "18"); put("device_model", "iPhone-16") })

        assertThat(android.os).isEqualTo("android-34")
        assertThat(android.locale.code).isEqualTo("de_DE")
        assertThat(ios.os).isEqualTo("iOS-18")
        assertThat(ios.model).isEqualTo("iPhone-16")
        // What is asked for by its name wins over the number.
        assertThat(StartDeviceMethod.deviceSpec(options { put("platform", "ios"); put("os_version", "17"); put("device_os", "iOS-18-2") }).os)
            .isEqualTo("iOS-18-2")
    }
}
