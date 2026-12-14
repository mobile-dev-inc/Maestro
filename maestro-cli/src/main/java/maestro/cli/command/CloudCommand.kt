package maestro.cli.command

import maestro.cli.CliError
import maestro.cli.api.ApiClient
import maestro.cli.cloud.CloudInteractor
import maestro.cli.cloud.EngineUploads
import maestro.cli.cloud.UploadPreparer
import maestro.cli.engine.Engine
import maestro.cli.engine.EngineApi
import maestro.cli.engine.Engines
import maestro.cli.engine.EngineProcess
import maestro.cli.util.PrintUtils
import maestro.utils.TempFileHandler
import picocli.CommandLine
import picocli.CommandLine.Option
import java.io.File
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

@CommandLine.Command(
    name = "cloud",
    description = [
        "Upload your flows on Cloud by using @|yellow `maestro cloud sample/app.apk flows_folder/`|@ (@|cyan https://app.maestro.dev|@)",
        "Provide your application file and a folder with Maestro flows to run them in parallel on multiple devices in the cloud",
        "By default, the command will block until all analyses have completed. You can use the --async flag to run the command asynchronously and exit immediately.",
    ]
)
internal class CloudCommand(
    /** One of them is asked about the flows, which are an engine's to know. See [EngineUploads]. */
    private val engines: Engines,
) : Callable<Int>, ChoosesEngine {

    /** The engine for the version of Maestro the flows are written for. With no flows given, there is none to choose. */
    override fun engine(): Engine {
        val flows = when {
            this::files.isInitialized && files.isNotEmpty() -> files.last()
            this::flowsFile.isInitialized -> flowsFile
            else -> return engines.maestro2
        }
        return engines.forFlows(listOf(flows), configFile)
    }

    @CommandLine.Spec
    var spec: CommandLine.Model.CommandSpec? = null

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

    override fun call(): Int {
        if (androidApiLevel != null) {
            PrintUtils.warn("--android-api-level is deprecated and will be removed in a future release. Use --device-os instead (e.g. --device-os=android-34).")
        }
        if (iOSVersion != null) {
            PrintUtils.warn("--ios-version is deprecated and will be removed in a future release. Use --device-os instead (e.g. --device-os=iOS-18-2).")
        }

        checkFiles()
        val engine = engine()

        TempFileHandler().use { temp ->
            // The engine is asked about the flows, and is not kept for as long as the cloud takes to run them.
            val prepared = EngineApi { EngineProcess(engine).startApi() }.use { engineApi ->
                prepare(EngineUploads(engineApi), temp.createTempDirectory().toPath())
            }

            return CloudInteractor(
                client = ApiClient(apiUrl ?: "https://api.copilot.mobile.dev"),
                failOnTimeout = failOnTimeout,
                waitTimeoutMs = TimeUnit.MINUTES.toMillis(resultWaitTimeout.toLong())
            ).upload(
                upload = prepared,
                async = async,
                flowFile = flowsFile,
                mapping = mapping,
                uploadName = uploadName,
                repoOwner = repoOwner,
                repoName = repoName,
                branch = branch,
                commitSha = commitSha,
                pullRequestId = pullRequestId,
                apiKey = apiKey,
                appBinaryId = appBinaryId,
                includeTags = includeTags,
                excludeTags = excludeTags,
                reportFormat = format,
                reportOutput = output,
                failOnCancellation = failOnCancellation,
                testSuiteName = testSuiteName,
                disableNotifications = disableNotifications,
                deviceLocale = deviceLocale,
                projectId = projectId,
                deviceModel = deviceModel,
                deviceOs = deviceOs,
                androidApiLevel = androidApiLevel,
                iOSVersion = iOSVersion,
                priority = priority,
            )
        }
    }

    /** Checks what can be checked of the files that were given without reading the flows. */
    private fun checkFiles() {
        if (configFile != null && configFile?.exists()?.not() == true) {
            throw CliError("The config file ${configFile?.absolutePath} does not exist.")
        }

        // Maintains backwards compatibility for this syntax: maestro cloud <appFile> <workspace>
        // App file can be optional now
        if (this::files.isInitialized) {
            when (files.size) {
                2 -> {
                    appFile = files[0]
                    flowsFile = files[1]
                }
                1 -> {
                    flowsFile = files[0]
                }
            }
        }

        val hasWorkspace = this::flowsFile.isInitialized
        val appGiven = appFile != null || appBinaryId != null

        if (!appGiven && !hasWorkspace) {
            throw CommandLine.MissingParameterException(spec!!.commandLine(), spec!!.findOption("--flows"), "Missing required parameters: '--app-file', " +
                "'--flows'. " +
                "Example:" +
                " maestro cloud --app-file <path> --flows <path>")
        }
        if (!hasWorkspace) throw CommandLine.MissingParameterException(spec!!.commandLine(), spec!!.findOption("--flows"), "Missing required parameter for option '--flows'")
    }

    /** Has what to send written into [dir], and checks that there is an app to run the flows on. */
    private fun prepare(uploads: UploadPreparer, dir: Path): UploadPreparer.Prepared {
        PrintUtils.message("Evaluating flow(s)...")
        val prepared = uploads.prepare(
            UploadPreparer.Request(
                flows = flowsFile,
                config = configFile,
                appFile = appFile,
                appBinaryId = appBinaryId,
                includeTags = includeTags,
                excludeTags = excludeTags,
                env = env,
                deviceModel = deviceModel,
                deviceOs = deviceOs,
                deviceLocale = deviceLocale,
            ),
            dir,
        )

        // Flows for a browser need no app, which is the engine's to tell.
        if (appFile == null && appBinaryId == null && !prepared.forBrowser) {
            throw CommandLine.MissingParameterException(spec!!.commandLine(), spec!!.findOption("--app-file"), "Missing required parameter for option '--app-file' or " +
                "'--app-binary-id'")
        }
        return prepared
    }
}
