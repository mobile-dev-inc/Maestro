package maestro.cli.engineapi

import device.SimctlIOSDevice
import ios.xctest.XCTestIOSDevice
import kotlinx.serialization.json.JsonObject
import maestro.Maestro
import maestro.cli.CliError
import maestro.cli.report.TestDebugReporter
import maestro.android.AndroidDeviceConnection
import maestro.device.DeviceService
import maestro.device.Device
import maestro.device.Platform
import maestro.drivers.AndroidDriver
import maestro.drivers.CdpWebDriver
import maestro.drivers.IOSDriver
import maestro.utils.CliInsights
import maestro.utils.TempFileHandler
import util.IOSDeviceType
import util.XCRunnerCLIUtils
import xcuitest.XCTestClient
import xcuitest.XCTestDriverClient
import xcuitest.installer.Context
import xcuitest.installer.LocalXCTestInstaller
import xcuitest.installer.LocalXCTestInstaller.IOSDriverConfig
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The devices this process is connected to. A device is connected to by the first request that names it, and
 * stays connected until the process ends.
 */
internal class DeviceSessions(
    /** Connects to a device. A test puts a device of its own here. */
    private val connect: (deviceId: String) -> Session = ::connectTo,
) : AutoCloseable {
    private val sessions = ConcurrentHashMap<String, Session>()

    /** Is told of each device, once it has been connected to. */
    @Volatile
    var onConnected: (Session) -> Unit = {}

    fun <T> withSession(
        deviceId: String,
        block: (Session) -> T,
    ): T {
        val session = sessions.computeIfAbsent(deviceId) {
            connect(deviceId).also { onConnected(it) }
        }
        return block(session)
    }

    override fun close() {
        sessions.values.forEach { session ->
            runCatching { session.close() }
        }
        sessions.clear()
    }

    /** A device this process is connected to. [platform] and [type] are as `devices` gives them. */
    class Session(
        val maestro: Maestro,
        val platform: String,
        val type: String,
        val deviceId: String,
        private val actions: Actions,
    ) {
        /** Has [receive] told of each tap, swipe and text sent to the device while [block] runs. */
        fun <T> reportingActions(receive: (JsonObject) -> Unit, block: () -> T): T {
            actions.listeners += receive
            try {
                return block()
            } finally {
                actions.listeners -= receive
            }
        }

        fun close() {
            maestro.close()
        }
    }

    /** Where a device's driver reports what it does to the screen. Someone listens only while a flow runs. */
    class Actions {
        val listeners = CopyOnWriteArrayList<(JsonObject) -> Unit>()

        fun report(action: JsonObject) {
            listeners.forEach { it(action) }
        }
    }

    private companion object {
        private const val DEFAULT_XCTEST_HOST = "127.0.0.1"
        private const val DEFAULT_XCTEST_PORT = 22087
        private const val WEB_DEVICE_ID = "chromium"

        fun connectTo(deviceId: String): Session {
            if (deviceId == WEB_DEVICE_ID) {
                return createWebSession()
            }

            val device = DeviceService.listConnectedDevices()
                .find { it.instanceId.equals(deviceId, ignoreCase = true) }
                ?: throw CliError("Device with id $deviceId is not connected")
            if (device.platform == Platform.IOS && device.deviceType != Device.DeviceType.SIMULATOR) {
                throw UnsupportedOperationException(
                    "Device ${device.instanceId} (${device.platform}/${device.deviceType}) is not supported by the MCP server"
                )
            }

            return when (device.platform) {
                Platform.ANDROID -> createAndroidSession(device)
                Platform.IOS -> createIosSession(device)
                Platform.WEB -> createWebSession()
            }
        }

        private fun createAndroidSession(device: Device.Connected): Session {
            val connection = AndroidDeviceConnection.byId(device.instanceId)
                ?: error("Unable to find device with id ${device.instanceId}")
            val actions = Actions()
            val driver = ActionReportingDriver(AndroidDriver(connection, device.instanceId, true), "android", actions::report)
            return Session(
                maestro = Maestro.android(driver),
                platform = "android",
                type = device.deviceType.name.lowercase(),
                deviceId = device.instanceId,
                actions = actions,
            )
        }

        private fun createIosSession(device: Device.Connected): Session {
            val actions = Actions()
            val driver = ActionReportingDriver(createIOSDriver(device.instanceId, device.deviceType), "ios", actions::report)
            return Session(
                maestro = Maestro.ios(driver, openDriver = true),
                platform = "ios",
                type = device.deviceType.name.lowercase(),
                deviceId = device.instanceId,
                actions = actions,
            )
        }

        private fun createWebSession(): Session {
            val actions = Actions()
            val driver = ActionReportingDriver(CdpWebDriver(isStudio = false, isHeadless = false, screenSize = null), "web", actions::report)
            driver.open()
            return Session(
                maestro = Maestro(driver),
                platform = "web",
                type = "browser",
                deviceId = WEB_DEVICE_ID,
                actions = actions,
            )
        }

        private fun createIOSDriver(
            deviceId: String,
            deviceType: Device.DeviceType,
        ): IOSDriver {
            require(deviceType == Device.DeviceType.SIMULATOR) {
                "Unsupported device type $deviceType for iOS platform"
            }

            val iOSDriverConfig = IOSDriverConfig(
                prebuiltRunner = false,
                sourceDirectory = "driver-iPhoneSimulator",
                context = Context.CLI,
                snapshotKeyHonorModalViews = null,
            )

            val tempFileHandler = TempFileHandler()
            val deviceController = SimctlIOSDevice(
                deviceId = deviceId,
                tempFileHandler = tempFileHandler,
            )

            val xcTestInstaller = LocalXCTestInstaller(
                deviceId = deviceId,
                host = DEFAULT_XCTEST_HOST,
                defaultPort = DEFAULT_XCTEST_PORT,
                reinstallDriver = true,
                deviceType = IOSDeviceType.SIMULATOR,
                iOSDriverConfig = iOSDriverConfig,
                deviceController = deviceController,
                tempFileHandler = tempFileHandler,
                logsDir = TestDebugReporter.getDebugOutputPath().toFile(),
            )

            val xcTestDevice = XCTestIOSDevice(
                deviceId = deviceId,
                client = XCTestDriverClient(
                    installer = xcTestInstaller,
                    client = XCTestClient(DEFAULT_XCTEST_HOST, DEFAULT_XCTEST_PORT),
                    reinstallDriver = true,
                ),
                getInstalledApps = { XCRunnerCLIUtils(tempFileHandler).listApps(deviceId) },
            )

            return IOSDriver(
                iosDevice = ios.LocalIOSDevice(
                    deviceId = deviceId,
                    xcTestDevice = xcTestDevice,
                    deviceController = deviceController,
                    insights = CliInsights,
                ),
                insights = CliInsights,
            )
        }
    }
}
