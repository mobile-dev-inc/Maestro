package maestro.cli.command

import maestro.cli.engine.Engine
import maestro.cli.engine.EngineOnly
import picocli.CommandLine

@CommandLine.Command(
    name = "start-device",
    description = [
        "Starts or creates an iOS Simulator or Android Emulator similar to the ones in Maestro Cloud"
    ]
)
@EngineOnly(Engine.MAESTRO_2)
internal class StartDeviceCommand : EngineCommand {

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    @CommandLine.Option(
        order = 0,
        names = ["--platform"],
        required = true,
        description = ["Platforms: android, ios, web"],
    )
    lateinit var platform: String

    @CommandLine.Option(
        order = 1,
        hidden = true,
        names = ["--os-version"],
        description = ["OS version to use:", "iOS: 16, 17, 18, 26", "Android: 28, 29, 30, 31, 33, 34"],
    )
    var osVersion: String? = null

    @CommandLine.Option(
        order = 2,
        names = ["--device-locale"],
        description = ["a combination of lowercase ISO-639-1 code and uppercase ISO-3166-1 code i.e. \"de_DE\" for Germany"],
    )
    var deviceLocale: String? = null

    @CommandLine.Option(
        order = 3,
        names = ["--device-model"],
        description = [
            "Device model to run against",
            "  iOS: iPhone-11, iPhone-17-Pro, etc. Run command: maestro list-devices",
            "  Android: pixel_6, pixel_7, etc. Run command: maestro list-devices"
        ],
    )
    var deviceModel: String? = null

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
    var deviceOs: String? = null

    @CommandLine.Option(
        order = 6,
        names = ["--force-create"],
        description = ["Will override existing device if it already exists"],
    )
    var forceCreate: Boolean = false
}
