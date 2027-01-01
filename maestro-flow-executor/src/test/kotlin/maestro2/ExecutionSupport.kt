package maestro.flowexecutor.maestro2

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import maestro.Maestro
import maestro.flowexecutor.conformance.RecordingFlowListener
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FlowEvent
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A workspace on disk for one test, and the output directories of the executions it runs. The root is a real
 * path, so a file the executor reports by real path compares equal to one built from [root].
 */
class TestWorkspace(dir: Path) {

    val root: Path = Files.createDirectories(dir.resolve("workspace")).toRealPath()
    private val outputs: Path = dir.resolve("outputs")
    private var executions = 0

    /** Writes a file of the workspace and returns its path. */
    fun write(relativePath: String, text: String): Path {
        val file = root.resolve(relativePath)
        Files.createDirectories(file.parent)
        Files.writeString(file, text.trimIndent())
        return file
    }

    /** Writes a flow and returns it as the executor takes it. */
    fun flow(text: String, relativePath: String = "flow.yaml"): FlowFile = FlowFile(write(relativePath, text), root)

    /** A new, empty output directory that exists, as the contract asks of a caller. */
    fun newOutputDir(): Path = Files.createDirectories(outputs.resolve("execution-${++executions}"))
}

/** One execution as a test reads it: the events a listener received, what `execute` returned or threw, and the output directory. */
class Ran(val events: List<FlowEvent>, val result: FlowExecutionResult?, val thrown: Throwable?, val outputDir: Path) {
    val flowStarted: List<FlowStarted> get() = events.filterIsInstance<FlowStarted>()
    val stepsStarted: List<StepStarted> get() = events.filterIsInstance<StepStarted>()
    val stepsFinished: List<StepFinished> get() = events.filterIsInstance<StepFinished>()
    val artifacts: List<ArtifactWritten> get() = events.filterIsInstance<ArtifactWritten>()
    val flowFinished: FlowFinished get() = events.filterIsInstance<FlowFinished>().single()

    /** The command ids of the steps, in the order the steps started. */
    val commandIds: List<String> get() = stepsStarted.map { it.commandId }

    /** The one step of a command that executes once. */
    fun step(commandId: String): StepStarted = stepsStarted.single { it.commandId == commandId }

    /** Every step of a command, in the order they started. */
    fun steps(commandId: String): List<StepStarted> = stepsStarted.filter { it.commandId == commandId }

    fun finished(step: StepStarted): StepFinished = stepsFinished.single { it.stepId == step.stepId }

    fun outcome(commandId: String): StepOutcome = finished(step(commandId)).outcome

    /** The failure of the one step of a command, which must have finished `Failed`. */
    fun failure(commandId: String): Failure = (outcome(commandId) as StepOutcome.Failed).failure
}

/** What the Maestro 2 executor's tests share: an executor that does not wait for elements, and ways to execute a flow. */
object Executions {

    /** No lookup timeout: the fake device's screen never changes, so waiting for a missing element only slows a test. */
    fun executor() = Maestro2FlowExecutor(lookupTimeoutMs = 0, optionalLookupTimeoutMs = 0)

    /** Executes a flow to its end and records it. */
    fun execute(
        workspace: TestWorkspace,
        flowFile: FlowFile,
        device: Maestro = FakeDevices.device(),
        executor: Maestro2FlowExecutor = executor(),
        listenersBefore: List<FlowListener> = emptyList(),
        options: (FlowOptions) -> FlowOptions = { it },
    ): Ran {
        val outputDir = workspace.newOutputDir()
        val recorder = RecordingFlowListener(outputDir)
        val outcome = runBlocking(Dispatchers.Default) {
            withTimeout(LIMIT) {
                runCatching {
                    executor.execute(flowFile, device, options(FlowOptions(emptyMap(), outputDir)), listenersBefore + recorder)
                }
            }
        }
        return Ran(recorder.events, outcome.getOrNull(), outcome.exceptionOrNull(), outputDir)
    }

    /**
     * Executes a flow that waits on [FakeDevices.LINK_THAT_NEVER_OPENS], and cancels it once the step of
     * [waitingCommandId] has started.
     */
    fun executeAndCancel(
        workspace: TestWorkspace,
        flowFile: FlowFile,
        waitingCommandId: String,
        listenersBefore: List<FlowListener> = emptyList(),
    ): Ran {
        val outputDir = workspace.newOutputDir()
        val recorder = RecordingFlowListener(outputDir)
        var outcome: Result<FlowExecutionResult>? = null
        runBlocking {
            // Not a child of this runBlocking, so a cancel that is ignored fails the test instead of hanging it.
            val job = CoroutineScope(Dispatchers.Default).launch {
                outcome = runCatching {
                    Executions.executor().execute(flowFile, FakeDevices.device(), FlowOptions(emptyMap(), outputDir), listenersBefore + recorder)
                }
            }
            withTimeout(LIMIT) {
                while (recorder.events.none { it is StepStarted && it.commandId == waitingCommandId }) {
                    check(!job.isCompleted) { "The execution ended before $waitingCommandId started: ${recorder.events}" }
                    delay(POLL)
                }
                job.cancel()
                job.join()
            }
        }
        return Ran(recorder.events, outcome?.getOrNull(), outcome?.exceptionOrNull(), outputDir)
    }

    private val LIMIT = 60.seconds
    private val POLL = 10.milliseconds
}
