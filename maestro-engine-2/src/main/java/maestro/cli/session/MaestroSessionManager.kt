/*
 *
 *  Copyright (c) 2022 mobile.dev inc.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 *
 */

package maestro.cli.session

import maestro.android.AndroidDeviceConnection
import ios.LocalIOSDevice
import ios.devicectl.DeviceControlIOSDevice
import device.SimctlIOSDevice
import ios.xctest.XCTestIOSDevice
import maestro.Driver
import maestro.Maestro
import maestro.device.Device
import maestro.cli.CliError
import maestro.cli.device.PickDeviceInteractor
import maestro.device.Platform
import maestro.utils.CliInsights
import maestro.cli.report.TestDebugReporter
import maestro.drivers.AndroidDriver
import maestro.drivers.CdpWebDriver
import maestro.drivers.IOSDriver
import maestro.orchestra.WorkspaceConfig.PlatformConfiguration
import maestro.orchestra.workspace.WorkspaceExecutionPlanner
import maestro.utils.TempFileHandler
import org.slf4j.LoggerFactory
import util.IOSDeviceType
import util.XCRunnerCLIUtils
import xcuitest.XCTestClient
import xcuitest.XCTestDriverClient
import xcuitest.installer.Context
import xcuitest.installer.LocalXCTestInstaller
import xcuitest.installer.LocalXCTestInstaller.*
import java.nio.file.Paths
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.pathString

object MaestroSessionManager {
    private const val defaultHost = "localhost"
    private const val defaultXctestHost = "127.0.0.1"
    private const val defaultXcTestPort = 22087

    private val executor = Executors.newScheduledThreadPool(1)
    private val logger = LoggerFactory.getLogger(MaestroSessionManager::class.java)


    fun <T> newSession(
        host: String?,
        port: Int?,
        driverHostPort: Int?,
        deviceId: String?,
        teamId: String? = null,
        platform: String? = null,
        isStudio: Boolean = false,
        isHeadless: Boolean = false,
        screenSize: String? = null,
        reinstallDriver: Boolean = true,
        deviceIndex: Int? = null,
        executionPlan: WorkspaceExecutionPlanner.ExecutionPlan? = null,
        block: (MaestroSession) -> T,
    ): T = block(
        openSession(
            host = host,
            port = port,
            driverHostPort = driverHostPort,
            deviceId = deviceId,
            teamId = teamId,
            platform = platform,
            isStudio = isStudio,
            isHeadless = isHeadless,
            screenSize = screenSize,
            reinstallDriver = reinstallDriver,
            deviceIndex = deviceIndex,
            platformConfiguration = executionPlan?.workspaceConfig?.platform,
        ).session
    )

    /** A session that [openSession] opened, and the kind of device it is on. */
    class OpenSession(
        val session: MaestroSession,
        val platform: Platform,
        val deviceType: Device.DeviceType,
    )

    /**
     * Opens a session on a device, which stays open until this process ends: it is then closed, unless another
     * Maestro is still using the device.
     *
     * [wrapDriver] stands between Maestro and the device's driver, for a caller that wants to see what is done
     * to the device.
     */
    fun openSession(
        host: String?,
        port: Int?,
        driverHostPort: Int?,
        deviceId: String?,
        teamId: String? = null,
        platform: String? = null,
        isStudio: Boolean = false,
        isHeadless: Boolean = false,
        screenSize: String? = null,
        reinstallDriver: Boolean = true,
        deviceIndex: Int? = null,
        platformConfiguration: PlatformConfiguration? = null,
        wrapDriver: ((Driver, Platform) -> Driver)? = null,
    ): OpenSession {
        val selectedDevice = selectDevice(
            host = host,
            port = port,
            driverHostPort = driverHostPort,
            deviceId = deviceId,
            teamId = teamId,
            platform = if(!platform.isNullOrEmpty()) Platform.fromString(platform) else null,
            deviceIndex = deviceIndex,
        )
        val sessionId = UUID.randomUUID().toString()
        val effectiveDeviceId = selectedDevice.device?.instanceId
            ?: selectedDevice.deviceId
            ?: sessionId // fallback: use session UUID as unique device key when no device ID is available

        val heartbeatFuture = executor.scheduleAtFixedRate(
            {
                try {
                    SessionStore.default.heartbeat(sessionId, selectedDevice.platform, effectiveDeviceId)
                } catch (e: Exception) {
                    logger.error("Failed to record heartbeat", e)
                }
            },
            0L,
            5L,
            TimeUnit.SECONDS
        )

        val session = createMaestro(
            selectedDevice = selectedDevice,
            connectToExistingSession = if (isStudio) {
                false
            } else {
                SessionStore.default.hasActiveSessionForDevice(
                    sessionId,
                    selectedDevice.platform,
                    effectiveDeviceId
                )
            },
            isStudio = isStudio,
            isHeadless = isHeadless,
            screenSize = screenSize,
            driverHostPort = driverHostPort,
            reinstallDriver = reinstallDriver,
            platformConfiguration = platformConfiguration,
            wrapDriver = wrapDriver,
        )
        Runtime.getRuntime().addShutdownHook(thread(start = false) {
            heartbeatFuture.cancel(true)
            SessionStore.default.delete(sessionId, selectedDevice.platform, effectiveDeviceId)
            if (SessionStore.default.shouldCloseSession(selectedDevice.platform, effectiveDeviceId)) {
                session.close()
            }
        })

        return OpenSession(session, selectedDevice.platform, selectedDevice.deviceType)
    }

    private fun selectDevice(
        host: String?,
        port: Int?,
        driverHostPort: Int?,
        deviceId: String?,
        platform: Platform? = null,
        teamId: String? = null,
        deviceIndex: Int? = null,
    ): SelectedDevice {

        if (deviceId == "chromium" || platform == Platform.WEB) {
            return SelectedDevice(
                platform = Platform.WEB,
                deviceType = Device.DeviceType.BROWSER
            )
        }

        if (host == null) {
            val device = PickDeviceInteractor.pickDevice(deviceId, driverHostPort, platform, deviceIndex)

            if (device.deviceType == Device.DeviceType.REAL && device.platform == Platform.IOS) {
                // Physical iOS devices are not yet supported. The driver for them
                // (ios.devicectl.DeviceControlIOSDevice) is an unfinished spike: almost every
                // method is `TODO("Not yet implemented")`, so a run would build the driver with
                // xcodebuild, install it, and only then blow up with NotImplementedError on the
                // flow's first launchApp. Fail here instead, before any of that work happens.
                throw CliError(
                    "Physical iOS devices are not yet supported. Maestro runs iOS flows on " +
                        "simulators only (physical devices are supported on Android).\n" +
                        "Connected iPhone: ${device.description}"
                )
            }
            return SelectedDevice(
                platform = device.platform,
                device = device,
                deviceType = device.deviceType
            )
        }

        if (isAndroid(host, port)) {
            val deviceType = when {
                deviceId?.startsWith("emulator") == true -> Device.DeviceType.EMULATOR
                else -> Device.DeviceType.REAL
            }
            return SelectedDevice(
                platform = Platform.ANDROID,
                host = host,
                port = port,
                deviceId = deviceId,
                deviceType = deviceType
            )
        }

        return SelectedDevice(
            platform = Platform.IOS,
            host = null,
            port = null,
            deviceId = deviceId,
            deviceType = Device.DeviceType.SIMULATOR
        )
    }

    private fun createMaestro(
        selectedDevice: SelectedDevice,
        connectToExistingSession: Boolean,
        isStudio: Boolean,
        isHeadless: Boolean,
        screenSize: String?,
        reinstallDriver: Boolean,
        driverHostPort: Int?,
        platformConfiguration: PlatformConfiguration? = null,
        wrapDriver: ((Driver, Platform) -> Driver)? = null,
    ): MaestroSession {
        return when {
            selectedDevice.device != null -> MaestroSession(
                maestro = when (selectedDevice.device.platform) {
                    Platform.ANDROID -> createAndroid(
                        selectedDevice.device.instanceId,
                        !connectToExistingSession,
                        driverHostPort,
                        reinstallDriver,
                        wrapDriver,
                    )

                    Platform.IOS -> createIOS(
                        selectedDevice.device.instanceId,
                        !connectToExistingSession,
                        driverHostPort,
                        reinstallDriver,
                        deviceType = selectedDevice.device.deviceType,
                        platformConfiguration = platformConfiguration,
                        wrapDriver = wrapDriver,
                    )

                    Platform.WEB -> pickWebDevice(isStudio, isHeadless, screenSize, wrapDriver)
                },
                device = selectedDevice.device,
            )

            selectedDevice.platform == Platform.ANDROID -> MaestroSession(
                maestro = pickAndroidDevice(
                    selectedDevice.host,
                    selectedDevice.port,
                    driverHostPort,
                    !connectToExistingSession,
                    reinstallDriver,
                    selectedDevice.deviceId,
                    wrapDriver,
                ),
                device = null,
            )

            selectedDevice.platform == Platform.IOS -> MaestroSession(
                maestro = pickIOSDevice(
                    deviceId = selectedDevice.deviceId,
                    openDriver = !connectToExistingSession,
                    driverHostPort = driverHostPort ?: defaultXcTestPort,
                    reinstallDriver = reinstallDriver,
                    platformConfiguration = platformConfiguration,
                    wrapDriver = wrapDriver,
                ),
                device = null,
            )

            selectedDevice.platform == Platform.WEB -> MaestroSession(
                maestro = pickWebDevice(isStudio, isHeadless, screenSize, wrapDriver),
                device = null
            )

            else -> error("Unable to create Maestro session")
        }
    }

    private fun Driver.wrapped(platform: Platform, wrapDriver: ((Driver, Platform) -> Driver)?): Driver =
        wrapDriver?.invoke(this, platform) ?: this

    private fun isAndroid(host: String?, port: Int?): Boolean {
        return try {
            val connection = if (port != null) {
                AndroidDeviceConnection.open(host ?: defaultHost, port)
            } else {
                AndroidDeviceConnection.discover(host ?: defaultHost)
                    ?: createAdbServerConnection()
                    ?: error("No android devices found.")
            }

            connection.close()

            true
        } catch (_: Exception) {
            false
        }
    }

    private fun pickAndroidDevice(
        host: String?,
        port: Int?,
        driverHostPort: Int?,
        openDriver: Boolean,
        reinstallDriver: Boolean,
        deviceId: String? = null,
        wrapDriver: ((Driver, Platform) -> Driver)? = null,
    ): Maestro {
        val resolvedDriverHostPort = driverHostPort ?: AndroidDeviceConnection.DEFAULT_DRIVER_HOST_PORT
        val connection = if (port != null) {
            AndroidDeviceConnection.open(host ?: defaultHost, port, resolvedDriverHostPort)
        } else if (deviceId != null) {
            AndroidDeviceConnection.byId(deviceId, host ?: defaultHost, resolvedDriverHostPort)
                ?: error("No Android device found with id '$deviceId' on host '${host ?: defaultHost}'")
        } else {
            AndroidDeviceConnection.discover(host ?: defaultHost, resolvedDriverHostPort)
                ?: createAdbServerConnection(resolvedDriverHostPort)
                ?: error("No android devices found.")
        }

        return Maestro.android(
            driver = AndroidDriver(connection, "", reinstallDriver).wrapped(Platform.ANDROID, wrapDriver),
            openDriver = openDriver,
        )
    }

    private fun createAdbServerConnection(
        driverHostPort: Int = AndroidDeviceConnection.DEFAULT_DRIVER_HOST_PORT,
    ): AndroidDeviceConnection? {
        return AndroidDeviceConnection.adbServer(adbServerPort = 5038, driverHostPort = driverHostPort)
    }

    private fun pickIOSDevice(
        deviceId: String?,
        openDriver: Boolean,
        driverHostPort: Int,
        reinstallDriver: Boolean,
        platformConfiguration: PlatformConfiguration?,
        wrapDriver: ((Driver, Platform) -> Driver)? = null,
    ): Maestro {
        val device = PickDeviceInteractor.pickDevice(deviceId, driverHostPort)
        return createIOS(
            device.instanceId,
            openDriver,
            driverHostPort,
            reinstallDriver,
            deviceType = device.deviceType,
            platformConfiguration = platformConfiguration,
            wrapDriver = wrapDriver,
        )
    }

    private fun createAndroid(
        instanceId: String,
        openDriver: Boolean,
        driverHostPort: Int?,
        reinstallDriver: Boolean,
        wrapDriver: ((Driver, Platform) -> Driver)? = null,
    ): Maestro {
        val resolvedDriverHostPort = driverHostPort ?: AndroidDeviceConnection.DEFAULT_DRIVER_HOST_PORT
        val connection = AndroidDeviceConnection.byId(instanceId, driverHostPort = resolvedDriverHostPort)
            ?: AndroidDeviceConnection.discover("localhost", resolvedDriverHostPort)
            ?: error("Unable to find device with id $instanceId")
        val driver = AndroidDriver(
            connection = connection,
            emulatorName = instanceId,
            reinstallDriver = reinstallDriver,
        )

        return Maestro.android(
            driver = driver.wrapped(Platform.ANDROID, wrapDriver),
            openDriver = openDriver,
        )
    }

    private fun createIOS(
        deviceId: String,
        openDriver: Boolean,
        driverHostPort: Int?,
        reinstallDriver: Boolean,
        platformConfiguration: PlatformConfiguration?,
        deviceType: Device.DeviceType,
        wrapDriver: ((Driver, Platform) -> Driver)? = null,
    ): Maestro {

        val iOSDeviceType = when (deviceType) {
            Device.DeviceType.REAL -> IOSDeviceType.REAL
            Device.DeviceType.SIMULATOR -> IOSDeviceType.SIMULATOR
            else -> {
                throw UnsupportedOperationException("Unsupported device type $deviceType for iOS platform")
            }
        }
        val iOSDriverConfig = when (deviceType) {
            Device.DeviceType.REAL -> {
                val maestroDirectory = Paths.get(System.getProperty("user.home"), ".maestro")
                val driverPath = maestroDirectory.resolve("maestro-iphoneos-driver-build").resolve("driver-iphoneos")
                    .resolve("Build").resolve("Products")
                IOSDriverConfig(
                    prebuiltRunner = false,
                    sourceDirectory = driverPath.pathString,
                    context = Context.CLI,
                    snapshotKeyHonorModalViews = platformConfiguration?.ios?.snapshotKeyHonorModalViews
                )
            }
            Device.DeviceType.SIMULATOR -> {
                IOSDriverConfig(
                    prebuiltRunner = false,
                    sourceDirectory =  "driver-iPhoneSimulator",
                    context = Context.CLI,
                    snapshotKeyHonorModalViews = platformConfiguration?.ios?.snapshotKeyHonorModalViews
                )
            }
             else -> throw UnsupportedOperationException("Unsupported device type $deviceType for iOS platform")
        }

        val tempFileHandler = TempFileHandler()
        val deviceController = when (deviceType) {
            Device.DeviceType.REAL -> {
                val device = util.LocalIOSDevice().listDeviceViaDeviceCtl(deviceId)
                val deviceCtlDevice = DeviceControlIOSDevice(deviceId = device.identifier)
                deviceCtlDevice
            }
            Device.DeviceType.SIMULATOR -> {
                val simctlIOSDevice = SimctlIOSDevice(
                    deviceId = deviceId,
                    tempFileHandler = tempFileHandler
                )
                simctlIOSDevice
            }
            else -> throw UnsupportedOperationException("Unsupported device type $deviceType for iOS platform")
        }

        val xcTestInstaller = LocalXCTestInstaller(
            deviceId = deviceId,
            host = defaultXctestHost,
            defaultPort = driverHostPort ?: defaultXcTestPort,
            reinstallDriver = reinstallDriver,
            deviceType = iOSDeviceType,
            iOSDriverConfig = iOSDriverConfig,
            deviceController = deviceController,
            tempFileHandler = tempFileHandler,
            logsDir = TestDebugReporter.getDebugOutputPath().toFile(),
        )

        val xcTestDriverClient = XCTestDriverClient(
            installer = xcTestInstaller,
            client = XCTestClient(defaultXctestHost, driverHostPort ?: defaultXcTestPort),
            reinstallDriver = reinstallDriver,
        )

        val xcRunnerCLIUtils = XCRunnerCLIUtils(tempFileHandler = tempFileHandler)
        val xcTestDevice = XCTestIOSDevice(
            deviceId = deviceId,
            client = xcTestDriverClient,
            getInstalledApps = { xcRunnerCLIUtils.listApps(deviceId) },
        )

        val iosDriver = IOSDriver(
            LocalIOSDevice(
                deviceId = deviceId,
                xcTestDevice = xcTestDevice,
                deviceController = deviceController,
                insights = CliInsights
            ),
            insights = CliInsights,
            xctestLogsDir = TestDebugReporter.getDebugOutputPath().toFile(),
        )

        return Maestro.ios(
            driver = iosDriver.wrapped(Platform.IOS, wrapDriver),
            openDriver = openDriver || xcTestDevice.isShutdown(),
        )
    }

    private fun pickWebDevice(
        isStudio: Boolean,
        isHeadless: Boolean,
        screenSize: String?,
        wrapDriver: ((Driver, Platform) -> Driver)? = null,
    ): Maestro {
        if (wrapDriver == null) return Maestro.web(isStudio, isHeadless, screenSize)
        // What Maestro.web does, with the caller's driver around the browser's.
        val driver = wrapDriver(CdpWebDriver(isStudio = isStudio, isHeadless = isHeadless, screenSize = screenSize), Platform.WEB)
        driver.open()
        return Maestro(driver)
    }

    private data class SelectedDevice(
        val platform: Platform,
        val device: Device.Connected? = null,
        val host: String? = null,
        val port: Int? = null,
        val deviceId: String? = null,
        val deviceType: Device.DeviceType,
    )

    data class MaestroSession(
        val maestro: Maestro,
        val device: Device? = null,
    ) {

        fun close() {
            maestro.close()
        }
    }
}
