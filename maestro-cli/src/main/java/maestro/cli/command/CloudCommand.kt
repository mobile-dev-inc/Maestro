package maestro.cli.command

import picocli.CommandLine
import picocli.CommandLine.Option
import java.io.File

@CommandLine.Command(
    name = "cloud",
    description = [
        "Upload your flows on Cloud by using @|yellow `maestro cloud sample/app.apk flows_folder/`|@ (@|cyan https://app.maestro.dev|@)",
        "Provide your application file and a folder with Maestro flows to run them in parallel on multiple devices in the cloud",
        "By default, the command will block until all analyses have completed. You can use the --async flag to run the command asynchronously and exit immediately.",
    ]
)
internal class CloudCommand : EngineCommand {

    @CommandLine.Mixin
    var disableANSIMixin: DisableAnsiMixin? = null

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    @CommandLine.Parameters(hidden = true, arity = "0..2", description = ["App file and/or Flow file i.e <appFile> <flowFile>"])
    lateinit var files: List<File>

    @Option(names = ["--config"], description = ["Optional .yaml configuration file for Flows. If not provided, Maestro will look for a config.yaml file in the root directory."])
    var configFile: File? = null

    @Option(names = ["--app-file"], description = ["App binary to run your Flows against"])
    var appFile: File? = null

    @Option(order = 1, names = ["--flows"], description = ["A Flow filepath or a folder path that contains Flows"])
    lateinit var flowsFile: File

    @Option(order = 0, names = ["--api-key", "--apiKey"], description = ["API key"])
    var apiKey: String? = null

    @Option(order = 1, names = ["--project-id", "--projectId"], description = ["Project Id"])
    var projectId: String? = null

    @Option(order = 2, names = ["--api-url", "--apiUrl"], description = ["API base URL"])
    var apiUrl: String? = null

    @Option(order = 3, names = ["--mapping"], description = ["dSYM file (iOS) or Proguard mapping file (Android)"])
    var mapping: File? = null

    @Option(order = 4, names = ["--repo-owner", "--repoOwner"], description = ["Repository owner (ie: GitHub organization or user slug)"])
    var repoOwner: String? = null

    @Option(order = 5, names = ["--repo-name", "--repoName"], description = ["Repository name (ie: GitHub repo slug)"])
    var repoName: String? = null

    @Option(order = 6, names = ["--branch"], description = ["The branch this upload originated from"])
    var branch: String? = null

    @Option(order = 7, names = ["--commit-sha", "--commitSha"], description = ["The commit SHA of this upload"])
    var commitSha: String? = null

    @Option(order = 8, names = ["--pull-request-id", "--pullRequestId"], description = ["The ID of the pull request this upload originated from"])
    var pullRequestId: String? = null

    @Option(order = 9, names = ["-e", "--env"], description = ["Environment variables to inject into your Flows"])
    var env: Map<String, String> = emptyMap()

    @Option(order = 10, names = ["--name"], description = ["Name of the upload"])
    var uploadName: String? = null

    @Option(order = 11, names = ["--async"], description = ["Run the upload asynchronously"])
    var async: Boolean = false

    @Option(order = 12, hidden = true, names = ["--android-api-level"], description = ["Android API level to run your flow against"])
    var androidApiLevel: Int? = null

    @Option(
        order = 13,
        names = ["--include-tags"],
        description = ["List of tags that will remove the Flows that does not have the provided tags"],
        split = ",",
    )
    var includeTags: List<String> = emptyList()

    @Option(
        order = 14,
        names = ["--exclude-tags"],
        description = ["List of tags that will remove the Flows containing the provided tags"],
        split = ",",
    )
    var excludeTags: List<String> = emptyList()

    @Option(
        order = 15,
        names = ["--format"],
        description = ["Test report format (default=\${DEFAULT-VALUE}): \${COMPLETION-CANDIDATES}"],
    )
    var format: ReportFormat = ReportFormat.NOOP

    @Option(
        names = ["--test-suite-name"],
        description = ["Test suite name"],
    )
    var testSuiteName: String? = null

    @Option(
        order = 16,
        names = ["--output"],
        description = ["File to write report into (default=report.xml)"],
    )
    var output: File? = null

    @Option(order = 17, hidden = true, names = ["--ios-version"], description = ["iOS version to run your flow against. Please use --device-os instead"])
    var iOSVersion: String? = null

    @Option(order = 18, names = ["--app-binary-id", "--appBinaryId"], description = ["The ID of the app binary previously uploaded to Maestro Cloud"])
    var appBinaryId: String? = null

    @Option(order = 19, names = ["--device-locale"], description = ["Locale that will be set to a device, ISO-639-1 code and uppercase ISO-3166-1 code i.e. \"de_DE\" for Germany"])
    var deviceLocale: String? = null

    @Option(order = 20, names = ["--device-model"], description = [
      "Device model to run your flow against.",
      "  iOS: iPhone-11, iPhone-17-Pro, etc. Run command: maestro list-cloud-devices",
      "  Android: pixel_6, pixel_7, etc. Run command: maestro list-cloud-devices"
    ])
    var deviceModel: String? = null

    @Option(order = 21, names = ["--device-os"], description = [
      "OS version to run your flow against, or a full Android system image.",
      "  iOS: iOS-18-2, iOS-26-2, etc. maestro list-cloud-devices",
      "  Android: android-33, android-34, etc. maestro list-cloud-devices",
      "  Android (full image): system-images;android-34;google_apis_playstore;arm64-v8a",
    ])
    var deviceOs: String? = null

    @Option(order = 22, names = ["--priority"], description = [
      "Queue priority of this upload within your organization: low, normal or high (default: normal).",
      "  Higher priority flows start before lower priority flows that are waiting in the queue.",
    ])
    var priority: UploadPriority? = null

    @Option(hidden = true, names = ["--fail-on-cancellation"], description = ["Fail the command if the upload is marked as cancelled"])
    var failOnCancellation: Boolean = false

    @Option(hidden = true, names = ["--fail-on-timeout"], description = ["Fail the command if the upload times outs"])
    var failOnTimeout: Boolean = true

    @Option(hidden = true, names = ["--disable-notifications"], description = ["Do not send the notifications configured in config.yaml"])
    var disableNotifications = false

    @Option(hidden = true, names = ["--timeout"], description = ["Minutes to wait until all flows complete"])
    var resultWaitTimeout = 60
}
