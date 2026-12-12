package maestro.cli.command

import maestro.cli.App
import maestro.cli.CliError
import maestro.cli.ShowHelpMixin
import maestro.cli.device.DeviceCreateUtil
import maestro.device.DeviceService
import maestro.cli.report.TestDebugReporter
import maestro.cli.util.EnvUtils
import maestro.device.CPU_ARCHITECTURE
import maestro.device.DeviceSpec
import maestro.device.Platform
import maestro.device.locale.AndroidLocale
import maestro.device.locale.IosLocale
import maestro.device.locale.WebLocale
import picocli.CommandLine
import java.util.concurrent.Callable

@CommandLine.Command(
    name = "start-device",
    description = [
        "Starts or creates an iOS Simulator or Android Emulator similar to the ones in Maestro Cloud"
    ]
)
class StartDeviceCommand : Callable<Int> {

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    // A `val` would compile to a final field; picocli writes this field reflectively.
    @CommandLine.ParentCommand
    private var parent: App? = null

    @CommandLine.Option(
        order = 0,
        names = ["--platform"],
        required = true,
        description = ["Platforms: android, ios, web"],
    )
    private lateinit var platform: String

    @Deprecated("Use --device-os instead")
    @CommandLine.Option(
        order = 1,
        hidden = true,
        names = ["--os-version"],
        description = ["OS version to use:", "iOS: 16, 17, 18, 26", "Android: 28, 29, 30, 31, 33, 34"],
    )
    private var osVersion: String? = null

    @CommandLine.Option(
        order = 2,
        names = ["--device-locale"],
        description = ["a combination of lowercase ISO-639-1 code and uppercase ISO-3166-1 code i.e. \"de_DE\" for Germany"],
    )
    private var deviceLocale: String? = null

    @CommandLine.Option(
        order = 3,
        names = ["--device-model"],
        description = [
            "Device model to run against",
            "  iOS: iPhone-11, iPhone-17-Pro, etc. Run command: maestro list-devices",
            "  Android: pixel_6, pixel_7, etc. Run command: maestro list-devices"
        ],
    )
    private var deviceModel: String? = null

    @CommandLine.Option(
        order = 4,
        names = ["--device-os"],
        description = [
            "OS version to use, or a full Android system image:",
            "  iOS: iOS-18-2, iOS-26-2 etc. maestro list-devices",
            "  Android: android-33, android-34, etc. maestro list-devices",
            "  Android (full image): system-images;android-34;google_apis_playstore;arm64-v8a",
        ],
    )
    private var deviceOs: String? = null

    @CommandLine.Option(
        order = 6,
        names = ["--force-create"],
        description = ["Will override existing device if it already exists"],
    )
    private var forceCreate: Boolean = false

    internal fun buildDeviceSpec(parsedPlatform: Platform): DeviceSpec = when (parsedPlatform) {
        Platform.ANDROID -> {
            val default = DeviceSpec.Android.DEFAULT
            val isFullImage = deviceOs?.startsWith("system-images;") == true
            val hostArchitecture = EnvUtils.getMacOSArchitecture()
            if (isFullImage) {
                val fullImage = deviceOs!!
                try {
                    DeviceSpec.Android(
                        model = deviceModel ?: default.model,
                        // A full-image --device-os supplies os via its 2nd segment.
                        os = fullImage.split(";")[1],
                        systemImageOverride = fullImage,
                        // AndroidLocale is a data class (no pre-defined constant); parse the default
                        locale = deviceLocale?.let { AndroidLocale.fromString(it) } ?: default.locale,
                        cpuArchitecture = hostArchitecture,
                    )
                } catch (e: IllegalArgumentException) {
                    val segments = fullImage.split(";")
                    if (segments.size == 4) {
                        val imageAbi = segments[3]
                        throw CliError(
                            "System image '$fullImage' targets $imageAbi, but this machine is ${hostArchitecture.value}. " +
                                "Use an image whose ABI matches your machine, e.g. " +
                                "${segments.dropLast(1).joinToString(";")};${hostArchitecture.value}."
                        )
                    } else {
                        throw CliError(
                            "'$fullImage' is not a valid system image. Expected " +
                                "'system-images;<os>;<tag>;<abi>', e.g. " +
                                "system-images;android-34;google_apis;${hostArchitecture.value}."
                        )
                    }
                }
            } else {
                DeviceSpec.Android(
                    // osVersion is nullable; ?.let prevents interpolating "android-null"
                    model = deviceModel ?: default.model,
                    os = deviceOs ?: osVersion?.let { "android-$it" } ?: default.os,
                    systemImageOverride = null,
                    // AndroidLocale is a data class (no pre-defined constant); parse the default
                    locale = deviceLocale?.let { AndroidLocale.fromString(it) } ?: default.locale,
                    cpuArchitecture = hostArchitecture,
                )
            }
        }
        Platform.IOS -> {
            val default = DeviceSpec.Ios.DEFAULT
            DeviceSpec.Ios(
                model = deviceModel ?: default.model,
                os = deviceOs ?: osVersion?.let { "iOS-$it" } ?: default.os,
                locale = deviceLocale?.let { IosLocale.fromString(it) } ?: default.locale,
            )
        }
        Platform.WEB -> {
            val default = DeviceSpec.Web.DEFAULT
            DeviceSpec.Web(
                model = deviceModel ?: default.model,
                os = deviceOs ?: osVersion ?: default.os,
                locale = deviceLocale?.let { WebLocale.fromString(it) } ?: default.locale,
            )
        }
    }

    override fun call(): Int {
        TestDebugReporter.install(null, printToConsole = parent?.verbose == true)

        if (EnvUtils.isWSL()) {
            throw CliError("This command is not supported in Windows WSL. You can launch your emulator manually.")
        }

        // Get the device configuration
        val parsedPlatform = Platform.fromString(platform)
        val deviceSpec: DeviceSpec = buildDeviceSpec(parsedPlatform)

        // Get/Create the device
        val device = DeviceCreateUtil.getOrCreateDevice(
            deviceSpec,
            forceCreate
        )

        // Snapshot the devices that are already connected so the freshly launched emulator can be
        // told apart from them. Without this, locale setup may be applied to a pre-existing device
        // (e.g. a physical phone or another emulator) instead of the one we just started (#2209).
        val connectedDevices = DeviceService.listConnectedDevices(
            host = parent?.host,
            port = parent?.port,
        ).map { it.instanceId }.toSet()

        // Start Device
        DeviceService.startDevice(
            device = device,
            driverHostPort = parent?.port,
            connectedDevices = connectedDevices,
        )

        return 0
    }
}
