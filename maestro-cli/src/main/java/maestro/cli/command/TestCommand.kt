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

package maestro.cli.command

import kotlinx.coroutines.runBlocking
import maestro.Maestro
import maestro.auth.ApiKey
import maestro.cli.App
import maestro.cli.CliError
import maestro.cli.DisableAnsiMixin
import maestro.cli.ShowHelpMixin
import maestro.cli.analytics.Analytics
import maestro.cli.analytics.TestRunFailedEvent
import maestro.cli.analytics.TestRunFinishedEvent
import maestro.cli.analytics.TestRunStartedEvent
import maestro.cli.analytics.WorkspaceRunFailedEvent
import maestro.cli.analytics.WorkspaceRunFinishedEvent
import maestro.cli.analytics.WorkspaceRunStartedEvent
import maestro.cli.model.FlowStatus
import maestro.cli.model.TestExecutionSummary
import maestro.cli.promotion.PromotionStateManager
import maestro.cli.report.ReportFormat
import maestro.cli.report.ReporterFactory
import maestro.cli.report.TestDebugReporter
import maestro.cli.runner.CliConsoleListener
import maestro.cli.runner.StepViewListener
import maestro.cli.runner.SuiteViewListener
import maestro.cli.runner.SummaryListener
import maestro.cli.runner.resultview.AnsiResultView
import maestro.cli.runner.resultview.PlainTextResultView
import maestro.cli.session.MaestroSessionManager
import maestro.cli.session.MaestroSessionManager.MaestroSession
import maestro.cli.session.asSessionPlan
import maestro.cli.util.CiUtils
import maestro.cli.util.FileUtils.isWebFlow
import maestro.cli.util.FlowEnv
import maestro.cli.util.FlowLoadErrors
import maestro.cli.util.PrintUtils
import maestro.cli.util.WorkspaceRoot
import maestro.cli.util.isPortAvailable
import maestro.cli.view.cyan
import maestro.cli.view.green
import maestro.cli.view.greenBox
import maestro.device.Device
import maestro.device.DeviceService
import maestro.device.Platform
import maestro.flowexecutor.contract.FlowExecutor
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.maestro2.Maestro2FlowExecutor
import maestro.flowrunner.FlowSuite
import maestro.flowrunner.FlowSuiteConfig
import maestro.flowrunner.FlowSuiteListener
import maestro.flowrunner.FlowSuiteLoadException
import maestro.flowrunner.FlowSuiteRunner
import maestro.flowrunner.SequentialFlowSuiteRunner
import maestro.flowrunner.Workspace
import maestro.orchestra.WorkspaceConfig
import maestro.orchestra.error.ValidationError
import maestro.orchestra.yaml.YamlCommandReader
import maestro.utils.isSingleFile
import okio.sink
import org.slf4j.LoggerFactory
import picocli.CommandLine
import picocli.CommandLine.Option
import java.io.File
import java.net.ServerSocket
import java.nio.file.Path
import java.time.LocalDate
import java.util.concurrent.Callable
import kotlin.io.path.absolutePathString
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.isRegularFile
import kotlin.io.path.notExists

@CommandLine.Command(
    name = "test",
    description = ["Test a Flow or set of Flows on a local iOS Simulator or Android Emulator"],
)
class TestCommand : Callable<Int> {

    @CommandLine.Mixin
    var disableANSIMixin: DisableAnsiMixin? = null

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    // A `val` would compile to a final field; picocli writes this field reflectively.
    @CommandLine.ParentCommand
    private var parent: App? = null

    @CommandLine.Parameters(description = ["One or more flow files or folders containing flow files"], arity = "1..*")
    private var flowFiles: Set<File> = emptySet()

    @Option(
        names = ["--config"],
        description = ["Optional YAML configuration file for the workspace. If not provided, Maestro will look for a config.yaml file in the workspace's root directory."]
    )
    private var configFile: File? = null

    // Options that were removed. They are still parsed, so that a run that passes one is told so in one
    // line and not with picocli's "unknown option" and the whole usage text.
    @Option(names = ["-s", "--shards"], hidden = true)
    private var removedShards: Int? = null

    @Option(names = ["--shard-split"], hidden = true)
    private var removedShardSplit: Int? = null

    @Option(names = ["--shard-all"], hidden = true)
    private var removedShardAll: Int? = null

    @Option(names = ["-c", "--continuous"], hidden = true)
    private var removedContinuous: Boolean = false

    @Option(names = ["--analyze"], hidden = true)
    private var removedAnalyze: Boolean = false

    @Option(names = ["-e", "--env"])
    private var env: Map<String, String> = emptyMap()

    @Option(
        names = ["--format"],
        description = ["Test report format (default=\${DEFAULT-VALUE}): \${COMPLETION-CANDIDATES}"],
        converter = [ReportFormat.Converter::class]
    )
    private var format: ReportFormat = ReportFormat.NOOP

    @Option(
        names = ["--test-suite-name"],
        description = ["Test suite name"],
    )
    private var testSuiteName: String? = null

    @Option(names = ["--output"])
    private var output: File? = null

    @Option(
        names = ["--debug-output"],
        description = ["Configures the debug output in this path, instead of default"],
    )
    private var debugOutput: String? = null

    @Option(
        names = ["--test-output-dir"],
        description = ["Directory for this run's artifacts — manifest.json, commands.json, logs/, takeScreenshot/, and startRecording/ written directly into it (overrides the default output location)"],
    )
    private var testOutputDir: String? = null

    @Option(
        names = ["--flatten-debug-output"],
        description = ["All file outputs from the test case are created in the folder without subfolders or timestamps for each run. It can be used with --debug-output. Useful for CI."]
    )
    private var flattenDebugOutput: Boolean = false

    @Option(
        names = ["--include-tags"],
        description = ["List of tags that will remove the Flows that does not have the provided tags"],
        split = ",",
    )
    private var includeTags: List<String> = emptyList()

    @Option(
        names = ["--exclude-tags"],
        description = ["List of tags that will remove the Flows containing the provided tags"],
        split = ",",
    )
    private var excludeTags: List<String> = emptyList()

    @Option(
        names = ["--headless"],
        description = ["(Web only) Run the tests in headless mode"],
    )
    private var headless: Boolean = false

    @Option(
        names = ["--screen-size"],
        description = ["(Web only) Set the size of the headless browser. Use the format {Width}x{Height}. Usage is --screen-size 1920x1080"],
    )
    private var screenSize: String? = null

    // Only --analyze used it. It is still accepted, and does nothing, so a script that passes it keeps working.
    @Suppress("unused")
    @Option(names = ["--api-url"], hidden = true)
    private var apiUrl: String? = null

    @Option(names = ["--api-key"], description = ["[Beta] API key for the AI commands (assertWithAI and the others)"])
    private var apiKey: String? = null

    @Option(
        names = ["--reinstall-driver"],
        description = ["Reinstalls driver before running the test. On iOS, reinstalls xctestrunner driver. On Android, reinstalls both driver and server apps. Set to false to skip reinstallation."],
        negatable = true,
        defaultValue = "true",
        fallbackValue = "true"
    )
    private var reinstallDriver: Boolean = true

    @Option(
        names = ["--apple-team-id"],
        description = ["The Team ID is a unique 10-character string generated by Apple that is assigned to your team's Apple account."],
        hidden = true
    )
    private var appleTeamId: String? = null

    @Option(names = ["-p", "--platform"], description = ["Select a platform to run on"])
    var platform: String? = null

    @Option(
        names = ["--device", "--udid"],
        description = ["Device ID to run on explicitly"],
    )
    var deviceId: String? = null

    @Option(names = ["--driver-host-port"], hidden = true)
    var driverHostPort: Int? = null

    @CommandLine.Spec
    lateinit var commandSpec: CommandLine.Model.CommandSpec

    private val logger = LoggerFactory.getLogger(TestCommand::class.java)

    // What the command needs from outside itself. Tests replace these, as they have no device.

    /** Makes the executor every flow of the run is read and executed with. */
    internal var executorFor: (apiKey: String?) -> FlowExecutor<Maestro> = { Maestro2FlowExecutor(apiKey = it) }

    internal var runner: FlowSuiteRunner = SequentialFlowSuiteRunner()

    internal var listConnectedDevices: (includeWeb: Boolean) -> List<Device.Connected> = { includeWeb ->
        DeviceService.listConnectedDevices(includeWeb = includeWeb, host = parent?.host, port = parent?.port)
    }

    /** Connects to a device, runs the block with the session, and closes the session. */
    internal var withSession: (deviceId: String, driverHostPort: Int, config: WorkspaceConfig, block: (MaestroSession) -> Int) -> Int =
        { deviceId, driverHostPort, config, block ->
            MaestroSessionManager.newSession(
                host = parent?.host,
                port = parent?.port,
                teamId = appleTeamId,
                driverHostPort = driverHostPort,
                deviceId = deviceId,
                platform = platform ?: parent?.platform,
                isHeadless = headless,
                screenSize = screenSize,
                reinstallDriver = reinstallDriver,
                executionPlan = config.asSessionPlan(),
                block = block,
            )
        }

    /** The flows to run, and the config of their workspace for the keys that are not about choosing flows. */
    private class Plan(val suite: FlowSuite, val workspaceConfig: WorkspaceConfig)

    /** One run's executor, with each flow read once however many times it is asked for. */
    private class Flows(val executor: FlowExecutor<Maestro>) {
        private val read = HashMap<FlowFile, FlowInfo?>()

        /** The flow as the executor reads it, or null when it does not load. */
        fun info(flowFile: FlowFile): FlowInfo? = read.getOrPut(flowFile) {
            try {
                executor.readFlow(flowFile)
            } catch (notLoading: InvalidFlowException) {
                null
            }
        }

        /** The name the flow's output folder is made from: the name its config gives, or else its file's name. */
        fun name(flowFile: FlowFile): String = info(flowFile)?.name ?: flowFile.path.nameWithoutExtension
    }

    internal fun includesWebFlow(suite: FlowSuite): Boolean = suite.flows.any { it.path.toFile().isWebFlow() }

    internal fun allFlowsAreWebFlow(suite: FlowSuite): Boolean =
        suite.flows.isNotEmpty() && suite.flows.all { it.path.toFile().isWebFlow() }

    override fun call(): Int {
        failOnRemovedOptions()

        TestDebugReporter.install(
            debugOutputPathAsString = debugOutput,
            flattenDebugOutput = flattenDebugOutput,
            printToConsole = parent?.verbose == true,
        )

        if (configFile != null && configFile?.exists()?.not() == true) {
            throw CliError("The config file ${configFile?.absolutePath} does not exist.")
        }

        if (screenSize != null && !screenSize!!.matches(Regex("\\d+x\\d+"))) {
            throw CliError("Invalid screen size format. Please use the format {Width}x{Height}, e.g. 1920x1080.")
        }

        val showsSuite = flowFiles.isSingleFile.not() || format != ReportFormat.NOOP
        val flows = Flows(executorFor(aiApiKey(showsSuite)))
        val plan = plan(flows.executor)

        // Update TestDebugReporter with the resolved test output directory
        TestDebugReporter.updateTestOutputDir(resolveTestOutputDir(plan.workspaceConfig))
        val debugOutputPath = TestDebugReporter.getDebugOutputPath()

        val flowCount = plan.suite.otherFlows.size
        val platform = parent?.platform ?: "unknown"
        val deviceCount = connectedDeviceCount(plan.suite)

        val result = try {
            runOnDevice(debugOutputPath, plan, flows)
        } catch (e: Exception) {
            // Track workspace failure for runtime errors
            if (flowCount > 1) {
                Analytics.trackEvent(WorkspaceRunFailedEvent(
                    error = e.message ?: "Unknown error occurred during workspace execution",
                    flowCount = flowCount,
                    platform = platform,
                    deviceCount = deviceCount,
                ))
            } else {
                Analytics.trackEvent(TestRunFailedEvent(
                    error = e.message ?: "Unknown error occurred during workspace execution",
                    platform = platform,
                ))
            }
            throw e
        }

        // Flush analytics events immediately after tracking the upload finished event
        Analytics.flush()

        return result
    }

    /**
     * The key the AI commands (`assertWithAI` and the others) call their service with: the one given with
     * `--api-key`, or else the one a login left. Without a key an AI command fails, or warns when optional,
     * and makes no request.
     *
     * @param showsSuite whether the run is shown one line a flow: several flows, or one with a report format.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun aiApiKey(showsSuite: Boolean): String? = apiKey ?: ApiKey.getToken()

    /**
     * How many devices the run could have used, for the event that says a run of several flows failed: the
     * device that was asked for when it is connected, and otherwise every connected device.
     */
    private fun connectedDeviceCount(suite: FlowSuite): Int {
        val connected = listConnectedDevices(includesWebFlow(suite)).map { it.instanceId }.toSet()
        val requested = (if (allFlowsAreWebFlow(suite)) "chromium" else deviceId ?: parent?.deviceId)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        return if (requested in connected) 1 else connected.size
    }

    private fun failOnRemovedOptions() {
        val removed = when {
            removedShards != null -> "--shards"
            removedShardSplit != null -> "--shard-split"
            removedShardAll != null -> "--shard-all"
            removedContinuous -> "--continuous"
            removedAnalyze -> "--analyze"
            else -> null
        }
        if (removed != null) throw CliError("The $removed option was removed in this version of Maestro.")

        if ((deviceId ?: parent?.deviceId).orEmpty().contains(",")) {
            throw CliError("--device takes one device ID. Running on several devices at once was removed in this version of Maestro.")
        }
    }

    /**
     * Finds the flows to run.
     *
     * The workspace's root is worked out from the paths that were given (see [WorkspaceRoot]). The config
     * that applies is the one `--config` names, or else the one in the first folder given that has one. A
     * run of one file applies no config to the choice of flows.
     */
    private fun plan(executor: FlowExecutor<Maestro>): Plan {
        val paths = flowFiles.map { it.toPath().toAbsolutePath() }
        paths.firstOrNull { it.notExists() }?.let {
            throw CliError("Flow path does not exist: ${it.absolutePathString()}")
        }
        val configPath = configFile?.toPath()?.toAbsolutePath() ?: WorkspaceRoot.configFileIn(paths)

        val root = WorkspaceRoot.of(paths)

        return try {
            // Read first with the reader of the whole config, so a config it rejects is rejected in its words.
            val workspaceConfig = configPath?.let { YamlCommandReader.readWorkspaceConfig(it) } ?: WorkspaceConfig()
            val suiteConfig = (configPath?.let { FlowSuiteConfig.fromFile(it) } ?: FlowSuiteConfig())
                .withCallerTags(includeTags, excludeTags)
            val suite = Workspace(root).loadFlowSuite(suiteConfig, executor, within = paths)
            Plan(suite, workspaceConfig)
        } catch (e: ValidationError) {
            throw CliError(e.message)
        } catch (e: FlowSuiteLoadException) {
            val oneFile = paths.singleOrNull()?.takeIf { it.isRegularFile() }
            throw CliError(oneFile?.let { FlowLoadErrors.messageForOneFile(e, it, root) } ?: FlowLoadErrors.message(e, root))
        }
    }

    private fun resolveTestOutputDir(workspaceConfig: WorkspaceConfig): Path? {
        // Command line flag takes precedence
        testOutputDir?.let { return File(it).toPath() }

        // Then check workspace config
        workspaceConfig.testOutputDir?.let { return File(it).toPath() }

        // No test output directory configured
        return null
    }

    private fun runOnDevice(debugOutputPath: Path, plan: Plan, flows: Flows): Int {
        val suite = plan.suite
        val includeWeb = includesWebFlow(suite)

        if (includeWeb) {
          PrintUtils.warn("Web support is in Beta. We would appreciate your feedback!\n")
        }

        val deviceId = selectDevice(suite, listConnectedDevices(includeWeb))

        // Show cloud promotion message if there are more than 5 tests (at most once per day)
        val flowCount = if (suite.otherFlows.isEmpty()) suite.orderedFlows.size else suite.otherFlows.size
        if (flowCount > 5) {
            showCloudFasterResultsPromotionMessageIfNeeded()
        }

        val driverHostPort = selectPort()
        logger.info("Selected device $deviceId using port $driverHostPort for ${suite.flows.size} flow(s)")

        var summary: TestExecutionSummary? = null
        val exitCode = withSession(deviceId, driverHostPort, plan.workspaceConfig) { session ->
            val optionsFor = { flowFile: FlowFile ->
                FlowOptions(
                    env = FlowEnv.external(env, deviceId),
                    // Each execution gets a folder of its own, named after the flow.
                    outputDir = TestDebugReporter.createFlowDir(debugOutputPath, flows.name(flowFile)),
                )
            }
            val isMultipleFiles = flowFiles.isSingleFile.not()
            val isAskingForReport = format != ReportFormat.NOOP
            if (isMultipleFiles || isAskingForReport) {
                summary = runShowingSuite(session, suite, flows, optionsFor)
                if (summary?.passedCount == summary?.totalTests) 0 else 1
            } else {
                runShowingSteps(session, suite, flows, optionsFor)
            }
        }

        // Show cloud debug promotion message if there are failures
        if (exitCode != 0) {
            showCloudDebugPromotionMessageIfNeeded()
        }

        summary?.saveReport()

        return exitCode
    }

    /**
     * The device to run on: the one that was asked for, or else the first connected device of the platform
     * that was asked for. A run of web flows only is always on the browser.
     */
    private fun selectDevice(suite: FlowSuite, connectedDevices: List<Device.Connected>): String {
        val requested = (if (allFlowsAreWebFlow(suite)) "chromium" else deviceId ?: parent?.deviceId)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        if (requested != null) {
            if (connectedDevices.none { it.instanceId == requested }) {
                throw CliError("Device $requested was requested, but it is not connected.")
            }
            return requested
        }

        val platform = platform ?: parent?.platform
        val connected = connectedDevices.filter { platform == null || it.platform == Platform.fromString(platform) }
        if (connected.isEmpty()) {
            PrintUtils.warn("You have 0 devices connected, which is not enough to run 1 shards. Missing 1 device(s).")
            throw CliError("Not enough devices connected (0) to run the requested number of shards (1).")
        }
        return connected.first().instanceId
    }

    private fun selectPort(): Int {
        val userPort = driverHostPort ?: parent?.driverHostPort
        if (userPort != null) {
            if (!isPortAvailable(userPort)) {
                throw CliError("Requested driver host port $userPort is not available")
            }
            return userPort
        }
        // Let the OS pick an available port. ServerSocket(0) guarantees no
        // collision — simpler than scanning a fixed range.
        return ServerSocket(0).use { it.localPort }
    }

    /** Runs one flow and shows each of its commands as it executes. */
    private fun runShowingSteps(
        session: MaestroSession,
        suite: FlowSuite,
        flows: Flows,
        optionsFor: (FlowFile) -> FlowOptions,
    ): Int {
        val maestro = session.maestro
        val device = session.device
        val flowFile = suite.flows.single()
        val flow = flows.info(flowFile) ?: throw CliError("Flow file is invalid: ${flowFile.path}")

        val resultView =
            if (DisableAnsiMixin.ansiEnabled) {
                AnsiResultView()
            } else {
                PlainTextResultView()
            }

        val startTime = System.currentTimeMillis()
        Analytics.trackEvent(TestRunStartedEvent(
            platform = device?.platform.toString()
        ))

        val stepView = StepViewListener(flow, device, resultView, deviceIsGone = { maestro.isShutDown() })
        stepView.showPending()
        val passed = runBlocking {
            runner.run(suite, flows.executor, maestro, optionsFor, listOf(stepView.forSuite(), logLines())).allPassed
        }
        val duration = System.currentTimeMillis() - startTime

        if (!passed) {
            printExitDebugMessage()
        }

        Analytics.trackEvent(
            TestRunFinishedEvent(
                status = if (passed) FlowStatus.SUCCESS else FlowStatus.ERROR,
                platform = device?.platform.toString(),
                durationMs = duration
            )
        )

        if (!flattenDebugOutput) {
            TestDebugReporter.deleteOldFiles()
        }

        return if (passed) 0 else 1
    }

    /** Runs the flows and shows one line for each as it ends. */
    private fun runShowingSuite(
        session: MaestroSession,
        suite: FlowSuite,
        flows: Flows,
        optionsFor: (FlowFile) -> FlowOptions,
    ): TestExecutionSummary {
        val startTime = System.currentTimeMillis()
        val totalFlowCount = suite.otherFlows.size
        Analytics.trackEvent(WorkspaceRunStartedEvent(
            flowCount = totalFlowCount,
            platform = parent?.platform.toString(),
            deviceCount = 1
        ))

        val summaryListener = SummaryListener(
            deviceName = session.device?.description,
            captureSteps = format == ReportFormat.HTML_DETAILED,
            flowInfo = flows::info,
        )
        runBlocking {
            runner.run(suite, flows.executor, session.maestro, optionsFor, listOf(SuiteViewListener(suite), summaryListener, logLines()))
        }

        val duration = System.currentTimeMillis() - startTime

        if (!flattenDebugOutput) {
            TestDebugReporter.deleteOldFiles()
        }

        Analytics.trackEvent(
            WorkspaceRunFinishedEvent(
                flowCount = totalFlowCount,
                deviceCount = 1,
                platform = parent?.platform.toString(),
                durationMs = duration
            )
        )
        return checkNotNull(summaryListener.summary) { "The run ended without a summary" }
    }

    /** The step view as a listener of a suite run. It has nothing to do for the suite's own two events. */
    private fun StepViewListener.forSuite(): FlowSuiteListener = object : FlowSuiteListener, FlowListener by this {}

    private fun logLines(): FlowSuiteListener = object : FlowSuiteListener, FlowListener by CliConsoleListener() {}

    private fun printExitDebugMessage() {
        println()
        println("==== Debug output (logs & screenshots) ====")
        PrintUtils.message(TestDebugReporter.getDebugOutputPath().absolutePathString())
    }

    private fun TestExecutionSummary.saveReport() {
        val reporter = ReporterFactory.buildReporter(format, testSuiteName)

        format.fileExtension?.let { extension ->
            (output ?: File("report$extension")).sink()
        }?.also { sink ->
            reporter.report(this, sink)
        }
    }

    private fun showCloudFasterResultsPromotionMessageIfNeeded() {
        // Don't show in CI environments
        if (CiUtils.getCiProvider() != null) {
            return
        }
        
        val promotionStateManager = PromotionStateManager()
        val today = LocalDate.now().toString()
        
        // Don't show if already shown today
        if (promotionStateManager.getLastShownDate("fasterResults") == today) {
            return
        }
        
        // Don't show if user has used cloud command within last 3 days
        if (promotionStateManager.wasCloudCommandUsedWithinDays(3)) {
            return
        }
        
        val command = "maestro cloud app_file flows_folder/"
        val message = "Get results faster by ${"executing flows in parallel".cyan()} on Maestro Cloud virtual devices. Run: \n${command.green()}"
        PrintUtils.info(message.greenBox())
        promotionStateManager.setLastShownDate("fasterResults", today)
    }

    private fun showCloudDebugPromotionMessageIfNeeded() {
        // Don't show in CI environments
        if (CiUtils.getCiProvider() != null) {
            return
        }
        
        val promotionStateManager = PromotionStateManager()
        val today = LocalDate.now().toString()

        // Don't show if already shown today
        if (promotionStateManager.getLastShownDate("debug") == today) {
          return
        }

        // Don't show if user has used cloud command within last 3 days
        if (promotionStateManager.wasCloudCommandUsedWithinDays(3)) {
          return
        }
        
        val command = "maestro cloud app_file flows_folder/"
        val message = "Debug tests faster by easy access to ${"test recordings, maestro logs, screenshots, and more".cyan()}.\n\nRun your flows on Maestro Cloud:\n${command.green()}"
        PrintUtils.info(message.greenBox())
        promotionStateManager.setLastShownDate("debug", today)
    }
}
