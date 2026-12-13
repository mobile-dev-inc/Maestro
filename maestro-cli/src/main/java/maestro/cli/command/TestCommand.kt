package maestro.cli.command

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import maestro.cli.CliError
import maestro.cli.api.ApiClient
import maestro.cli.engine.Engine
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApiException
import maestro.cli.engine.EngineDevice
import maestro.cli.engine.EngineOnly
import maestro.cli.engine.FlowPlan
import maestro.cli.engine.dieOfInterrupt
import maestro.cli.insights.TestAnalysis
import maestro.cli.model.TestExecutionSummary
import maestro.cli.promotion.CloudPromotion
import maestro.cli.report.ReporterFactory
import maestro.cli.runner.ContinuousFlow
import maestro.cli.runner.ShardPlan
import maestro.cli.runner.TestDevices
import maestro.cli.runner.TestFlow
import maestro.cli.runner.TestOutput
import maestro.cli.runner.TestSuite
import maestro.cli.runner.resultview.AnsiResultView
import maestro.cli.runner.resultview.PlainTextResultView
import maestro.cli.util.PrintUtils
import maestro.cli.view.AnsiOutput
import maestro.cli.view.box
import maestro.utils.isSingleFile
import okio.sink
import picocli.CommandLine
import picocli.CommandLine.Option
import java.io.File
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.absolutePathString

/**
 * `maestro test`: runs flows on the devices of this machine.
 *
 * The client runs them: it asks an engine which flows there are, and runs them one at a time through the
 * engine's API. More than one flow, or one that a report is wanted of, is a suite: the flows run one after
 * another, on each device with an engine of its own, and the client says how each went. One flow on its own
 * ([runsOneFlow]) has its commands shown as they run, and with `--continuous` runs again each time it changes.
 */
@CommandLine.Command(
    name = "test",
    description = ["Test a Flow or set of Flows on a local iOS Simulator or Android Emulator"],
)
internal class TestCommand(private val engine: Engine) : Callable<Int> {

    @CommandLine.ParentCommand
    private var parent: MaestroCommand? = null

    @CommandLine.Spec
    lateinit var commandSpec: CommandLine.Model.CommandSpec

    @CommandLine.Mixin
    var disableANSIMixin: DisableAnsiMixin? = null

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    @CommandLine.Parameters(description = ["One or more flow files or folders containing flow files"], arity = "1..*")
    var flowFiles: Set<File> = emptySet()

    @Option(
        names = ["--config"],
        description = ["Optional YAML configuration file for the workspace. If not provided, Maestro will look for a config.yaml file in the workspace's root directory."]
    )
    var configFile: File? = null

    @Option(
        names = ["-s", "--shards"],
        description = ["Number of parallel shards to distribute tests across"],
    )
    var legacyShardCount: Int? = null

    @Option(
        names = ["--shard-split"],
        description = ["Run the tests across N connected devices, splitting the tests evenly across them"],
    )
    var shardSplit: Int? = null

    @Option(
        names = ["--shard-all"],
        description = ["Run all the tests across N connected devices"],
    )
    var shardAll: Int? = null

    @Option(names = ["-c", "--continuous"])
    var continuous: Boolean = false

    @Option(names = ["-e", "--env"])
    var env: Map<String, String> = emptyMap()

    @Option(
        names = ["--format"],
        description = ["Test report format (default=\${DEFAULT-VALUE}): \${COMPLETION-CANDIDATES}"],
        converter = [ReportFormat.Converter::class]
    )
    var format: ReportFormat = ReportFormat.NOOP

    @Option(
        names = ["--test-suite-name"],
        description = ["Test suite name"],
    )
    var testSuiteName: String? = null

    @Option(names = ["--output"])
    var output: File? = null

    @Option(
        names = ["--debug-output"],
        description = ["Configures the debug output in this path, instead of default"],
    )
    var debugOutput: String? = null

    @Option(
        names = ["--test-output-dir"],
        description = ["Directory for this run's artifacts — manifest.json, commands.json, logs/, takeScreenshot/, and startRecording/ written directly into it (overrides the default output location)"],
    )
    var testOutputDir: String? = null

    @Option(
        names = ["--flatten-debug-output"],
        description = ["All file outputs from the test case are created in the folder without subfolders or timestamps for each run. It can be used with --debug-output. Useful for CI."]
    )
    var flattenDebugOutput: Boolean = false

    @Option(
        names = ["--include-tags"],
        description = ["List of tags that will remove the Flows that does not have the provided tags"],
        split = ",",
    )
    var includeTags: List<String> = emptyList()

    @Option(
        names = ["--exclude-tags"],
        description = ["List of tags that will remove the Flows containing the provided tags"],
        split = ",",
    )
    var excludeTags: List<String> = emptyList()

    @EngineOnly(Engine.MAESTRO_2)
    @Option(
        names = ["--headless"],
        description = ["(Web only) Run the tests in headless mode"],
    )
    var headless: Boolean = false

    @EngineOnly(Engine.MAESTRO_2)
    @Option(
        names = ["--screen-size"],
        description = ["(Web only) Set the size of the headless browser. Use the format {Width}x{Height}. Usage is --screen-size 1920x1080"],
    )
    var screenSize: String? = null

    @EngineOnly(Engine.MAESTRO_2)
    @Option(
        names = ["--analyze"],
        description = ["[Beta] Enhance the test output analysis with AI Insights"],
    )
    var analyze: Boolean = false

    @Option(names = ["--api-url"], description = ["[Beta] API base URL"])
    var apiUrl: String = "https://api.copilot.mobile.dev"

    @Option(names = ["--api-key"], description = ["[Beta] API key"])
    var apiKey: String? = null

    @EngineOnly(Engine.MAESTRO_2)
    @Option(
        names = ["--reinstall-driver"],
        description = ["Reinstalls driver before running the test. On iOS, reinstalls xctestrunner driver. On Android, reinstalls both driver and server apps. Set to false to skip reinstallation."],
        negatable = true,
        defaultValue = "true",
        fallbackValue = "true"
    )
    var reinstallDriver: Boolean = true

    @EngineOnly(Engine.MAESTRO_2)
    @Option(
        names = ["--apple-team-id"],
        description = ["The Team ID is a unique 10-character string generated by Apple that is assigned to your team's Apple account."],
        hidden = true
    )
    var appleTeamId: String? = null

    @Option(names = ["-p", "--platform"], description = ["Select a platform to run on"])
    var platform: String? = null

    @Option(
        names = ["--device", "--udid"],
        description = ["Device ID to run on explicitly, can be a comma separated list of IDs: --device \"Emulator_1,Emulator_2\" "],
    )
    var deviceId: String? = null

    @EngineOnly(Engine.MAESTRO_2)
    @Option(names = ["--driver-host-port"], hidden = true)
    var driverHostPort: Int? = null

    /**
     * Whether what was asked for is run as one flow, with its commands shown as they run, rather than as a
     * suite: one file, no report, and not the same file on every device.
     */
    fun runsOneFlow(): Boolean = flowFiles.isSingleFile && format == ReportFormat.NOOP && (shardAll ?: 1) <= 1

    override fun call(): Int {
        if (shardSplit != null && shardAll != null) {
            throw CliError("Options --shard-split and --shard-all are mutually exclusive.")
        }

        if (legacyShardCount != null) {
            PrintUtils.warn("--shards option is deprecated and will be removed in the next Maestro version. Use --shard-split or --shard-all instead.")
            shardSplit = legacyShardCount
        }

        if (configFile != null && configFile?.exists()?.not() == true) {
            throw CliError("The config file ${configFile?.absolutePath} does not exist.")
        }

        if (screenSize != null && !screenSize!!.matches(Regex("\\d+x\\d+"))) {
            throw CliError("Invalid screen size format. Please use the format {Width}x{Height}, e.g. 1920x1080.")
        }

        val output = TestOutput(debugOutput, flattenDebugOutput)
        val engines = CopyOnWriteArrayList<EngineApi>()
        // Each engine keeps its log with the files of the run, and prints it as well when asked to.
        fun newEngine(): EngineApi = EngineApi(engine, output.logs, parent?.verbose == true).also { engines += it }
        // Whether this process is ending: then the engines go away under the run, which is no failure of it.
        val leaving = AtomicBoolean()
        Runtime.getRuntime().addShutdownHook(Thread({ leaving.set(true) }, "leaving"))
        // An interrupt ends this process as it ends one that does not handle it, once the engines have closed
        // their devices: a shell then stops the loop it runs maestro in.
        if (!System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
            dieOfInterrupt(after = {
                leaving.set(true)
                engines.forEach { it.close() }
            })
        }

        try {
            return run(output, ::newEngine, leaving::get)
        } catch (e: Throwable) {
            // The run was cut short, and what failed is the engines going away. This process ends with them,
            // with nothing more to say.
            while (leaving.get()) Thread.sleep(Long.MAX_VALUE)
            throw e
        } finally {
            engines.forEach { it.close() }
        }
    }

    /** Runs the flows on engines that [newEngine] starts, and returns the exit code. [leaving] says whether this process is ending. */
    private fun run(output: TestOutput, newEngine: () -> EngineApi, leaving: () -> Boolean): Int {
        val first = newEngine()
        val plan = asking {
            FlowPlan.ask(
                first,
                FlowPlan.Request(flows = flowFiles.toList(), config = configFile, includeTags = includeTags, excludeTags = excludeTags),
            )
        }
        // The user's word on where the files go, then the workspace's.
        val folder = output.folder((testOutputDir ?: plan.outputDir)?.let { File(it).toPath() })
        val shards = ShardPlan.of(plan, shardSplit, shardAll)

        if (plan.flows.any { it.url != null }) {
            PrintUtils.warn("Web support is in Beta. We would appreciate your feedback!\n")
        }

        val devices = TestDevices.choose(
            devices = asking { EngineDevice.list(first, deviceOptions()) },
            flows = plan.flows,
            asked = deviceId ?: parent?.deviceId,
            platform = platform ?: parent?.platform,
        )
        val requestedShards = ShardPlan.requested(shardSplit, shardAll)
        val missingDevices = requestedShards - devices.size
        if (missingDevices > 0) {
            PrintUtils.warn("You have ${devices.size} devices connected, which is not enough to run $requestedShards shards. Missing $missingDevices device(s).")
            throw CliError("Not enough devices connected (${devices.size}) to run the requested number of shards ($requestedShards).")
        }

        shards.warning?.let { PrintUtils.warn(it) }
        shards.notice?.let { PrintUtils.info(it) }
        if (shards.flowCount > 5) CloudPromotion.fasterResults()

        if (runsOneFlow()) {
            val flow = plan.flows.first()
            if (!continuous) return runFlow(first, devices.first(), flow, engineOptions(plan, aiOutput = folder), folder)

            // A flow that is run again each time it changes leaves no files, as it never did.
            if (!flattenDebugOutput) TestOutput.deleteOldRuns(folder)
            ContinuousFlow(devices.first(), env, engineOptions(plan, aiOutput = null), newEngine, leaving) {
                AnsiResultView("> Press [ENTER] to restart the Flow\n\n")
            }.run(flow.path.toFile(), first)
        }

        if (continuous) {
            throw CommandLine.ParameterException(
                commandSpec.commandLine(),
                "Continuous mode is not supported when running multiple flows. (${flowFiles.joinToString(", ")})",
            )
        }

        val options = engineOptions(plan, aiOutput = folder)
        val sharded = shards.shards.size > 1
        val summaries = inParallel(shards.shards.mapIndexed { index, groups ->
            {
                TestSuite(
                    engine = if (index == 0) first else newEngine(),
                    device = devices[index],
                    shardIndex = index.takeIf { sharded },
                    env = env,
                    options = options,
                    folder = folder,
                    captureSteps = format == ReportFormat.HTML_DETAILED,
                ).run(groups)
            }
        })

        val passed = summaries.sumOf { it.passedCount ?: 0 }
        val total = summaries.sumOf { it.totalTests ?: 0 }
        if (passed != total) CloudPromotion.debug()

        summaries.merged()?.let { save(it) }
        if (sharded) printShards(passed, total, summaries)
        if (!flattenDebugOutput) TestOutput.deleteOldRuns(folder)
        // The analysis is Maestro Cloud's, which is the client's to ask.
        if (analyze) TestAnalysis(ApiClient(apiUrl), apiKey).analyze(folder)
        return if (passed == total) 0 else 1
    }

    /** One flow on its own: its commands are shown as they run, and where its files are is said when it failed. */
    private fun runFlow(engine: EngineApi, device: EngineDevice, flow: FlowPlan.Flow, options: JsonObject, folder: Path): Int {
        val passed = TestFlow(engine, device, env, options, folder) {
            if (AnsiOutput.ansiEnabled) AnsiResultView() else PlainTextResultView()
        }.run(flow)

        if (!passed) {
            println()
            println("==== Debug output (logs & screenshots) ====")
            PrintUtils.message(folder.absolutePathString())
        }
        if (!flattenDebugOutput) TestOutput.deleteOldRuns(folder)
        if (!passed) CloudPromotion.debug()
        // The analysis is Maestro Cloud's, which is the client's to ask.
        if (analyze) TestAnalysis(ApiClient(apiUrl), apiKey).analyze(folder)
        return if (passed) 0 else 1
    }

    /** What the engine says is wrong is the user's to read. */
    private fun <T> asking(ask: () -> T): T = try {
        ask()
    } catch (e: EngineApiException) {
        throw CliError(e.message.orEmpty())
    }

    /** Runs each of [shards] at the same time as the others, and fails with the first of them that fails. */
    private fun inParallel(shards: List<() -> TestExecutionSummary>): List<TestExecutionSummary> {
        shards.singleOrNull()?.let { return listOf(it()) }
        val pool = Executors.newFixedThreadPool(shards.size) { task -> Thread(task, "shard").apply { isDaemon = true } }
        try {
            return shards.map { shard -> pool.submit<TestExecutionSummary> { shard() } }.map { running ->
                try {
                    running.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * What the user asked of the engine in particular, by the names the Maestro 2 engine has for it, on top of
     * what the engine's plan asked to be handed back.
     */
    private fun engineOptions(plan: FlowPlan, aiOutput: Path?): JsonObject = JsonObject(
        plan.options + deviceOptions() + buildJsonObject {
            put("reinstall_driver", reinstallDriver)
            if (headless) put("headless", true)
            screenSize?.let { put("screen_size", it) }
            (driverHostPort ?: parent?.driverHostPort)?.let { put("driver_host_port", it) }
            appleTeamId?.let { put("apple_team_id", it) }
            (platform ?: parent?.platform)?.let { put("platform", it) }
            if (analyze) put("analyze", true)
            // What the AI commands of the flows find is kept with the files of the run.
            aiOutput?.let { put("ai_output", it.toAbsolutePath().toString()) }
        }
    )

    /** Where the engine is to look for devices, when not on this machine. */
    private fun deviceOptions(): JsonObject = buildJsonObject {
        parent?.host?.let { put("host", it) }
        parent?.port?.let { put("port", it) }
    }

    private fun printShards(passed: Int, total: Int, summaries: List<TestExecutionSummary>) {
        val lines = listOf("Passed: $passed/$total") +
            summaries.map { "[ ${it.suites.first().deviceName} ] - ${it.passedCount ?: 0}/${it.totalTests ?: 0}" }
        PrintUtils.message(lines.joinToString("\n").box())
    }

    private fun save(summary: TestExecutionSummary) {
        val reporter = ReporterFactory.buildReporter(format, testSuiteName)
        format.fileExtension?.let { extension ->
            (output ?: File("report$extension")).sink()
        }?.also { sink ->
            reporter.report(summary, sink)
        }
    }

    private fun List<TestExecutionSummary>.merged(): TestExecutionSummary? = reduceOrNull { acc, summary ->
        TestExecutionSummary(
            passed = acc.passed && summary.passed,
            suites = acc.suites + summary.suites,
            passedCount = sumOf { it.passedCount ?: 0 },
            totalTests = sumOf { it.totalTests ?: 0 },
        )
    }
}
