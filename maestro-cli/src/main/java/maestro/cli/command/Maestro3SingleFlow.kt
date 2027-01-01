package maestro.cli.command

import dev.mobile.devicecore.prototype.api.ANDROID_EMU
import dev.mobile.devicecore.prototype.api.Device
import dev.mobile.devicecore.prototype.api.IOS_SIM
import dev.mobile.devicecore.prototype.api.TargetId
import dev.mobile.devicecore.prototype.api.TargetSelector
import dev.mobile.devicecore.prototype.api.adaptors.android.AndroidDeviceProvider
import dev.mobile.devicecore.prototype.api.adaptors.ios.IosDeviceProvider
import kotlinx.coroutines.runBlocking
import maestro.cli.util.EnvUtils
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.flowexecutor.maestro3.executor.Maestro3FlowExecutor
import maestro.flowexecutor.maestro3.executor.stepTraceListener
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.nameWithoutExtension

// The hidden `--maestro-3` option of `maestro test`: one flow file, on the Maestro 3 executor, on one device that
// device-core connects. It is how the Maestro 3 executor is reached until the suite runner can reach it, and it
// goes when the runner does. Nothing here is used by the normal `maestro test` path.

/** What `maestro test --maestro-3` was asked for, as the command line gave it. */
internal class Maestro3Request(
    val flow: Path,
    val platform: String?,
    val udid: String?,
    val env: Map<String, String>,
    val outputRoot: Path,
    /** The user's home directory. The walk for the workspace root does not look at it, or at a folder above it. */
    val home: Path = Path.of(System.getProperty("user.home")),
)

internal sealed interface Maestro3Plan {
    /** One execution, ready to start. Nothing has been created and no device has been reached. */
    class Run(val flowFile: FlowFile, val options: FlowOptions, val platform: DevicePlatform, val udid: String?) : Maestro3Plan

    /** The request cannot be run, and [message] says why. */
    class Refuse(val message: String) : Maestro3Plan
}

private const val ONE_FLOW_FILE = "--maestro-3 runs one flow file"

/** The variable a flow reads the device's id from, as in Maestro 2. */
private const val DEVICE_UDID = "MAESTRO_DEVICE_UDID"

/**
 * Decides what one request executes. It reaches no device and creates nothing.
 *
 * - The workspace root is the nearest folder that holds `config.yaml`, starting at the flow's own folder. The
 *   walk up goes no further than the first folder that holds a `.git` entry, which is still looked at, and it
 *   never looks at the user's home directory or at a folder above it: a `config.yaml` there is some other
 *   program's, and would make everything under it readable by the flow. When no folder looked at holds
 *   `config.yaml`, the root is the flow's own folder.
 * - The output directory is `maestro3/<the flow file's name, without its extension>` under the request's output
 *   root. The executor needs a folder of its own, so one that holds anything is refused.
 * - The env is what `-e` gave. When a device was named, `MAESTRO_DEVICE_UDID` is its id, whatever `-e` said.
 *   Shell variables are not passed.
 */
internal fun planMaestro3(request: Maestro3Request): Maestro3Plan {
    val flow = request.flow.toAbsolutePath().normalize()
    if (Files.isDirectory(flow)) {
        return Maestro3Plan.Refuse("$ONE_FLOW_FILE, and $flow is a folder.")
    }
    val platform = when (request.platform?.lowercase()) {
        "android" -> DevicePlatform.Android
        "ios" -> DevicePlatform.Ios
        null -> return Maestro3Plan.Refuse("--maestro-3 needs a platform: pass --platform android or --platform ios.")
        else -> return Maestro3Plan.Refuse(
            "--maestro-3 runs on android or ios, not on \"${request.platform}\": pass --platform android or --platform ios.",
        )
    }
    val outputDir = request.outputRoot.toAbsolutePath().normalize().resolve("maestro3").resolve(flow.nameWithoutExtension)
    if (Files.isDirectory(outputDir) && Files.list(outputDir).use { it.findAny().isPresent }) {
        return Maestro3Plan.Refuse("The output directory $outputDir is not empty. Remove it, or pass another --test-output-dir.")
    }
    val udid = request.udid?.takeIf { it.isNotBlank() }
    val env = if (udid == null) request.env else request.env + (DEVICE_UDID to udid)
    return Maestro3Plan.Run(FlowFile(flow, workspaceRootOf(flow, request.home.toAbsolutePath().normalize())), FlowOptions(env = env, outputDir = outputDir), platform, udid)
}

private fun workspaceRootOf(flow: Path, home: Path): Path =
    generateSequence(flow.parent) { folder -> folder.parent.takeUnless { Files.exists(folder.resolve(".git")) } }
        .takeWhile { !home.startsWith(it) }
        .firstOrNull { Files.isRegularFile(it.resolve("config.yaml")) }
        ?: flow.parent

/**
 * Executes the plan on the device it names, and gives the exit code: 0 when the flow passed, 1 otherwise.
 *
 * It prints one line for each finished step, then the result. When the environment variable `MAESTRO_STEP_TRACE`
 * is set, the step trace is written to the file it names.
 */
internal suspend fun runMaestro3(plan: Maestro3Plan.Run): Int {
    val device = connect(plan.platform, plan.udid)
    try {
        Files.createDirectories(plan.options.outputDir)
        val trace = System.getenv("MAESTRO_STEP_TRACE")?.let { Files.newBufferedWriter(Path.of(it)) }
        try {
            val listeners = listOfNotNull(stepLines(System.out), trace?.let(::stepTraceListener))
            val result = Maestro3FlowExecutor(platformOf = { plan.platform })
                .execute(plan.flowFile, device, plan.options, listeners)
            resultLines(result, plan.options.outputDir).forEach(::println)
            return if (result.verdict == Verdict.Passed) 0 else 1
        } finally {
            trace?.close()
        }
    } finally {
        device.close()
    }
}

private suspend fun connect(platform: DevicePlatform, udid: String?): Device =
    when (platform) {
        DevicePlatform.Android -> AndroidDeviceProvider().connect(TargetSelector(TargetId.ANDROID_EMU, udid))
        DevicePlatform.Ios -> IosDeviceProvider().connect(TargetSelector(TargetId.IOS_SIM, udid))
    }

/**
 * What `maestro test --maestro-3` does with its arguments. A refusal is printed to the error stream, and exits 1.
 *
 * @param testOutputDir what `--test-output-dir` gave. Without it the output root is a folder named for the time,
 * under `tests` in Maestro's state folder, which is where `maestro test` puts its debug output.
 */
internal fun maestro3ExitCode(
    flows: Collection<Path>,
    platform: String?,
    udid: String?,
    env: Map<String, String>,
    testOutputDir: Path?,
): Int {
    val outputRoot = testOutputDir
        ?: EnvUtils.xdgStateHome().resolve("tests").resolve(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss")))
    val plan = when (val flow = flows.singleOrNull()) {
        null -> Maestro3Plan.Refuse("$ONE_FLOW_FILE, and ${flows.size} were given.")
        else -> planMaestro3(Maestro3Request(flow, platform, udid, env, outputRoot))
    }
    return when (plan) {
        is Maestro3Plan.Refuse -> {
            System.err.println(plan.message)
            1
        }
        is Maestro3Plan.Run -> runBlocking { runMaestro3(plan) }
    }
}

private const val OUTCOME_WIDTH = 9

/**
 * A listener that writes one line to [out] for each finished step: how it ended, then its description, indented
 * by its depth. A step that warned gets its failure's detail on the lines after its own, one level deeper than
 * the step, since that failure is not the result's and nothing else prints it. A step that failed gets no detail
 * here: the result prints it, once.
 */
internal fun stepLines(out: Appendable): FlowListener = object : FlowListener {
    private val open = mutableMapOf<Int, Pair<Int, String>>()

    override suspend fun onStepStarted(event: StepStarted) {
        val depth = event.parentStepId?.let { open[it]?.first?.plus(1) } ?: 0
        open[event.stepId] = depth to event.description
    }

    override suspend fun onStepFinished(event: StepFinished) {
        val (depth, description) = open.remove(event.stepId) ?: return
        val (word, why, warning) = when (val outcome = event.outcome) {
            StepOutcome.Passed -> Triple("passed", null, null)
            is StepOutcome.Skipped -> Triple("skipped", outcome.reason, null)
            is StepOutcome.Warned -> Triple("warned", "${outcome.failure.code}: ${outcome.failure.message}", outcome.failure)
            is StepOutcome.Failed -> Triple("failed", "${outcome.failure.code}: ${outcome.failure.message}", null)
        }
        out.appendLine(word.padEnd(OUTCOME_WIDTH) + "  ".repeat(depth) + description + (why?.let { ": $it" } ?: ""))
        val under = " ".repeat(OUTCOME_WIDTH) + "  ".repeat(depth + 1)
        warning?.let(::detailLines)?.forEach { out.appendLine(under + it) }
    }
}

/**
 * What is printed when an execution ends: the verdict, the failure's code and message, the failure's detail when
 * it has one, and where the output is. It is the one place the detail of the result's failure is printed.
 */
internal fun resultLines(result: FlowExecutionResult, outputDir: Path): List<String> =
    listOf(result.verdict.name) +
        result.failure?.let { listOf("${it.code}: ${it.message}") + detailLines(it).map { line -> "  $line" } }.orEmpty() +
        "Output: $outputDir"

/** How many lines of a failure's detail are printed. An app crash has its whole crash report as its detail. */
private const val DETAIL_LINES = 40

/**
 * The lines of a failure's detail, without the blank ones. A failure with no detail, or a blank one, has none.
 * A detail of more than [DETAIL_LINES] lines has that many, then a line that says how many were left out. That
 * line names no file: the executor writes a failure's detail to no file of the output directory.
 */
private fun detailLines(failure: Failure): List<String> {
    val lines = failure.detail?.lines()?.filter { it.isNotBlank() }?.map { it.trimEnd() }.orEmpty()
    val leftOut = lines.size - DETAIL_LINES
    return when {
        leftOut <= 0 -> lines
        leftOut == 1 -> lines.take(DETAIL_LINES) + "(1 more line of detail is not shown)"
        else -> lines.take(DETAIL_LINES) + "($leftOut more lines of detail are not shown)"
    }
}
