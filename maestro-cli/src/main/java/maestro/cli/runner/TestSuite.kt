package maestro.cli.runner

import kotlinx.serialization.json.JsonObject
import maestro.cli.CliError
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApiException
import maestro.cli.engine.EngineDevice
import maestro.cli.engine.FlowEnv
import maestro.cli.engine.FlowPlan
import maestro.cli.engine.FlowRun
import maestro.cli.model.FlowStatus
import maestro.cli.model.TestExecutionSummary
import maestro.cli.util.PrintUtils
import maestro.cli.util.WorkingDirectory
import maestro.cli.view.TestSuiteStatusView
import maestro.cli.view.TestSuiteStatusView.TestSuiteViewModel
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds

/**
 * Runs flows on one device, one after another, and says how each went as it ends: what `maestro test` does
 * with more than one flow, or with one that a report is wanted of.
 *
 * It runs what it is given. When a run is spread over devices, there is one of these for each device, and
 * [shardIndex] says which, for what it prints and for what the flows are told.
 */
internal class TestSuite(
    private val engine: EngineApi,
    private val device: EngineDevice,
    private val shardIndex: Int?,
    /** What the user gave the flows. */
    private val env: Map<String, String>,
    /** The engine's own options: what the user asked of it, and what its plan asked to be handed back. */
    private val options: JsonObject,
    /** Where the files of the run go. Each flow gets a folder of its own in it. */
    private val folder: Path,
    /** Whether the report wants each command of a flow, and not only how the flow went. */
    private val captureSteps: Boolean = false,
) {
    private val shardPrefix = shardIndex?.let { "[shard ${it + 1}] " }.orEmpty()

    /** Throws [CliError] when the engine could not run a flow at all, such as on a device it cannot connect to. */
    fun run(groups: List<FlowPlan.Group>): TestExecutionSummary {
        if (groups.all { it.flows.isEmpty() }) throw CliError("${shardPrefix}No flows returned from the tag filter used")

        val results = mutableListOf<TestExecutionSummary.FlowResult>()

        // The engine connects to the device for the first flow it is asked to run, and says when it has.
        engine.onEvent { event -> if (event.name == "connected") started() }.use {
            for (group in groups) {
                for (flow in group.flows) {
                    val result = run(flow)
                    results += result
                    if (result.status == FlowStatus.ERROR && group.stopOnFailure) {
                        PrintUtils.message("${shardPrefix}Flow ${result.name} failed and continueOnFailure is set to false, aborting running sequential Flows")
                        println()
                        break
                    }
                }
            }
        }

        // From start to end, and not the sum of the flows, so that a report's start and duration say the same.
        val suiteStartedAt = started()
        val duration = (System.currentTimeMillis() - suiteStartedAt).milliseconds
        val passed = results.none { it.status == FlowStatus.ERROR }

        TestSuiteStatusView.showSuiteResult(
            TestSuiteViewModel(
                status = if (passed) FlowStatus.SUCCESS else FlowStatus.ERROR,
                duration = duration,
                shardIndex = shardIndex,
                flows = results.map { TestSuiteViewModel.FlowResult(name = it.name, status = it.status, duration = it.duration) },
            ),
        )

        return TestExecutionSummary(
            passed = passed,
            suites = listOf(
                TestExecutionSummary.SuiteResult(
                    passed = passed,
                    flows = results,
                    duration = duration,
                    startTime = suiteStartedAt,
                    deviceName = device.name,
                )
            ),
            passedCount = results.count { it.status == FlowStatus.SUCCESS },
            totalTests = results.size,
        )
    }

    /**
     * The suite starts once there is a device to run on, which is when the user is told to wait for the flows,
     * and returns when that was. It is the first of: the engine saying it has connected, a flow starting, and
     * a flow having ended.
     */
    @Synchronized
    private fun started(): Long {
        suiteStartedAt?.let { return it }
        PrintUtils.message("${shardPrefix}Waiting for flows to complete...")
        return System.currentTimeMillis().also { suiteStartedAt = it }
    }

    private var suiteStartedAt: Long? = null

    private fun run(flow: FlowPlan.Flow): TestExecutionSummary.FlowResult {
        val steps = Steps()
        var name = flow.name
        var flowStartedAt = System.currentTimeMillis()
        val run = try {
            FlowRun.run(
                engine,
                FlowRun.Request(
                    device = device.id,
                    flow = flow.path.toFile(),
                    env = FlowEnv.forShard(FlowEnv.withShell(env), shardIndex),
                    artifacts = TestOutput.flowFolder(folder, flow.name, shardIndex),
                    options = options,
                ),
                object : FlowRun.Listener {
                    override fun onFlow(flow: FlowRun.Flow) {
                        started()
                        // The flow is read, and what comes next is its run.
                        flowStartedAt = System.currentTimeMillis()
                        if (flow.name.isNotEmpty()) name = flow.name
                        steps.onFlow(flow)
                    }

                    override fun onCommand(update: FlowRun.CommandUpdate) = steps.onCommand(update)
                },
            )
        } catch (e: EngineApiException) {
            throw CliError(shardPrefix + e.message.orEmpty())
        }
        started()
        val status = if (run.passed) FlowStatus.SUCCESS else FlowStatus.ERROR
        val duration = run.durationMs.milliseconds

        TestSuiteStatusView.showFlowCompletion(
            TestSuiteViewModel.FlowResult(
                name = name,
                status = status,
                duration = duration,
                shardIndex = shardIndex,
                error = run.error?.message,
            )
        )

        return TestExecutionSummary.FlowResult(
            name = name,
            fileName = flow.path.toFile().nameWithoutExtension,
            filePath = fromWorkingDirectory(flow.path),
            status = status,
            // A report has room for what went wrong in full, where the engine has more than a line of it.
            failure = if (run.passed) null else TestExecutionSummary.Failure(
                message = shardPrefix + (run.error?.detail ?: run.error?.message ?: "Unknown error"),
            ),
            duration = duration,
            startTime = flowStartedAt,
            properties = flow.properties,
            tags = flow.tags,
            steps = if (captureSteps) steps.results() else emptyList(),
        )
    }

    /** The commands of a flow that ran, in the order they started, for a report that lists them: the hidden ones too. */
    private class Steps {
        private class Step(var text: String, var status: FlowRun.Status = FlowRun.Status.PENDING, var durationMs: Long? = null)

        private val texts = HashMap<String, String>()
        private val ran = LinkedHashMap<String, Step>()

        fun onFlow(flow: FlowRun.Flow) {
            fun take(commands: List<FlowRun.Command>?) {
                commands?.forEach { command ->
                    texts[command.id] = command.text
                    take(command.onStart)
                    take(command.commands)
                    take(command.onComplete)
                }
            }
            take(flow.onStart)
            take(flow.commands)
            take(flow.onComplete)
        }

        fun onCommand(update: FlowRun.CommandUpdate) {
            update.text?.let { text ->
                texts[update.id] = text
                ran[update.id]?.text = text
            }
            val status = update.status ?: return
            if (status == FlowRun.Status.RUNNING) {
                // A command that runs again is listed where it ran last.
                ran.remove(update.id)
                ran[update.id] = Step(texts[update.id].orEmpty())
            }
            val step = ran[update.id] ?: return
            step.status = status
            update.durationMs?.let { step.durationMs = it }
        }

        fun results(): List<TestExecutionSummary.StepResult> = ran.values.mapIndexed { index, step ->
            TestExecutionSummary.StepResult(
                description = "${index + 1}. ${step.text}",
                status = step.status.name,
                duration = when (val duration = step.durationMs) {
                    null -> "<1ms"
                    else -> if (duration >= 1000) "%.1fs".format(duration / 1000.0) else "${duration}ms"
                },
            )
        }
    }

    private companion object {
        /** A path as it reads from where maestro was run, or in full when it is not under there. */
        fun fromWorkingDirectory(path: Path): String {
            val absolute = path.toAbsolutePath().normalize()
            val cwd = WorkingDirectory.baseDir.toPath().toAbsolutePath().normalize()
            val relative = runCatching { cwd.relativize(absolute) }.getOrNull()
            return relative
                ?.takeIf { it.toString().isNotEmpty() && !it.startsWith("..") }
                ?.toString()
                ?: absolute.toString()
        }
    }
}
