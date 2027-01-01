package maestro.flowexecutor.maestro3.behavior

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import maestro.flowexecutor.conformance.Bundle
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FlowEvent
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.executor.ExecutionPorts
import maestro.flowexecutor.maestro3.executor.FlowExecution
import maestro.flowexecutor.maestro3.executor.Maestro3FlowExecutor
import maestro.flowexecutor.maestro3.interpreter.Caps
import maestro.flowexecutor.maestro3.interpreter.Clock
import maestro.flowexecutor.maestro3.interpreter.StepEvidence
import maestro.flowexecutor.maestro3.interpreter.StepEvidenceListener
import maestro.utils.TempFileHandler
import maestro.utils.artifacts.ArtifactManifest
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** How a step ended, without the failure: what a case compares. */
enum class Ended { Passed, Skipped, Warned, Failed }

/**
 * One step, as a case compares it.
 *
 * @property description the step's description, from its `StepStarted`.
 * @property failureCode the code of the failure a `Failed` or `Warned` step ended with.
 */
data class StepSummary(val description: String, val outcome: Ended, val failureCode: String? = null)

/**
 * What came of executing one flow.
 *
 * @property steps one summary per step that finished, in the order the steps started.
 * @property verdict the result's verdict. After a cancel it is the one `FlowFinished` carried.
 * @property failure the result's failure.
 * @property events every event the first listener received, in order.
 * @property evidence the evidence each step gave, by step id. A step that gave none is not a key.
 * @property outputFiles every file in the output directory, as a path from it with `/` between segments, sorted.
 * @property outsideOutput everything that appeared outside the output directory, in the folder the harness made
 * to hold it, as a path from that folder (the output directory is `bundle/output` there). A file that left the
 * output directory by one `..` or by two lands there; one that climbs further is not seen. Empty when the
 * execution wrote only where it may.
 * @property manifest `manifest.json` as it is on disk, or null when there is none.
 * @property manifestJson the text of `manifest.json`, or null when there is none.
 * @property workspaceUnchanged whether every file, folder and link of the workspace is as it was before.
 * @property rethrewCancellation whether a `CancellationException` came out of the execution.
 * @property returned what `execute` returned, or null when it rethrew a cancellation. [verdict] and [failure]
 * are then those of `FlowFinished`.
 */
@Suppress("LongParameterList") // One value per thing a case may ask about.
internal class Execution(
    val steps: List<StepSummary>,
    val verdict: Verdict,
    val failure: Failure?,
    val events: List<FlowEvent>,
    val evidence: Map<Int, StepEvidence>,
    val outputFiles: List<String>,
    val outsideOutput: List<String>,
    val manifest: ArtifactManifest?,
    val manifestJson: String?,
    val workspaceUnchanged: Boolean,
    val rethrewCancellation: Boolean,
    val returned: FlowExecutionResult?,
)

/**
 * Cancels the execution it is given to, as the caller of `execute` would, from wherever the test likes: the
 * fake device's answer, a server a script calls, a timer. `FakeDevice { cancel.now(); awaitCancellation() }`
 * cancels while the step is in flight, where `cancelAt` cancels between an event and what follows it.
 */
class Cancel {
    private val action = AtomicReference<(() -> Unit)?>(null)

    /** Cancels the execution. It fails when no execution has been started with this handle. */
    fun now() {
        val cancel = action.get() ?: throw AssertionError("this Cancel was not given to execute(), or the execution has not started")
        cancel()
    }

    internal fun bind(cancel: () -> Unit) = action.set(cancel)
}

/**
 * Executes a flow, given as text, on a fake device, and gives back what a case can ask about. It enters where
 * `Maestro3FlowExecutor.execute` does once it has wrapped its device: the same `FlowExecution`, with the ports
 * it built. So the loader, the evaluator, the interpreter, the script engine and the artifact writer are
 * the real ones, unless the case itself puts something over a port with [ports].
 *
 * The flow is written as `flow.yaml` in a workspace made for this call, with [files] and [links] beside it. The
 * output directory is a folder named `output`, empty, two folders down (`bundle/output`) inside a folder made
 * for this call, so a file that leaves the output directory by one `..` or by two can be seen. All of it is
 * gone when this returns, so a `Path` in what comes back names a file that is no longer there.
 *
 * It waits 30 seconds for the execution to end and fails the test when it has not.
 *
 * @param flow the flow's text. Its common indent is taken off, so it can be written indented in the test.
 * @param files other files of the workspace, by path from its root with `/` between segments. The text of
 * each has its common indent taken off too.
 * @param env the caller's variables: `FlowOptions.env`.
 * @param options changes the options, which start as [env], the output directory and the defaults.
 * @param listeners the caller's listeners. They come after the one that collects [Execution.events].
 * @param cancelAt cancels the execution when an event it accepts arrives, inside that listener call.
 * @param links symbolic links to make in the workspace, by path from its root, each to the path it points at.
 * @param flowFile changes what the executor is given, which starts as `flow.yaml` in the workspace. A case
 * about unsaved text sets `text`, and the path then need not be a file.
 * @param cancel a handle the test keeps, to cancel the execution itself.
 * @param ports changes the ports the execution built, before it uses them. A case about teardown puts a
 * port that counts or holds up a call over the real one: `{ it.copy(scripts = Counting(it.scripts)) }`.
 */
@Suppress("LongParameterList") // Every parameter but the flow has a default, and a case names the few it sets.
internal fun execute(
    flow: String,
    device: FakeDevice = FakeDevice(),
    files: Map<String, String> = emptyMap(),
    env: Map<String, String> = emptyMap(),
    options: (FlowOptions) -> FlowOptions = { it },
    listeners: List<FlowListener> = emptyList(),
    cancelAt: ((FlowEvent) -> Boolean)? = null,
    caps: Caps = Caps(),
    links: Map<String, Path> = emptyMap(),
    flowFile: (FlowFile) -> FlowFile = { it },
    cancel: Cancel = Cancel(),
    ports: (ExecutionPorts) -> ExecutionPorts = { it },
): Execution = inWorkspace(files + (FLOW_FILE to flow), links) { workspace ->
    inWorkspace(emptyMap()) { outputParent ->
        val outputDir = Files.createDirectories(outputParent.resolve(OUTPUT_DIR))
        val before = snapshot(workspace)
        val running = CoroutineScope(Dispatchers.Default + Job())
        val ended = CompletableDeferred<Result<FlowExecutionResult>>()
        val collector = CollectingListener { event -> if (cancelAt?.invoke(event) == true) running.cancel() }
        val execution = running.launch(start = CoroutineStart.LAZY) {
            // Bound here, where the execution has started: a coroutine cancelled before it starts never runs at all.
            cancel.bind { running.cancel() }
            ended.complete(
                runCatching {
                    val flowExecution = FlowExecution(
                        flowFile = flowFile(FlowFile(workspace.resolve(FLOW_FILE), workspace)),
                        options = options(FlowOptions(env = env, outputDir = outputDir)),
                        listeners = listOf(collector) + listeners,
                        clock = Clock { Instant.now() },
                        device = device,
                    )
                    flowExecution.execute(ports(flowExecution.ports), caps)
                },
            )
        }

        val outcome = try {
            execution.start()
            runBlocking { withTimeoutOrNull(LIMIT_MS) { ended.await() } }
        } finally {
            running.cancel()
        }
            ?: throw AssertionError("the execution did not end in ${LIMIT_MS / MS_PER_SECOND} seconds")

        val thrown = outcome.exceptionOrNull()
        if (thrown != null && thrown !is CancellationException) throw AssertionError("execute threw, and it never should", thrown)
        val result = outcome.getOrNull()
            ?: collector.events.filterIsInstance<FlowFinished>().lastOrNull()?.result
            ?: throw AssertionError("execute rethrew a cancellation and sent no FlowFinished", thrown)

        val manifestFile = outputDir.resolve(Bundle.MANIFEST)
        val hasManifest = Files.isRegularFile(manifestFile)
        Execution(
            steps = summaries(collector.events),
            verdict = result.verdict,
            failure = result.failure,
            events = collector.events,
            evidence = collector.evidence,
            outputFiles = Bundle.filesIn(outputDir).sorted(),
            outsideOutput = snapshot(outputParent).keys.filterNot {
                it == OUTPUT_PARENT || it == OUTPUT_DIR || it.startsWith("$OUTPUT_DIR/")
            }.sorted(),
            manifest = if (hasManifest) Bundle.readManifest(outputDir) else null,
            manifestJson = if (hasManifest) Files.readString(manifestFile) else null,
            workspaceUnchanged = snapshot(workspace) == before,
            rethrewCancellation = thrown is CancellationException,
            returned = outcome.getOrNull(),
        )
    }
}

/**
 * What is wrong with a flow, as `readFlow` reports it: empty when the flow loads. The parameters are those of
 * [execute].
 */
fun load(
    flow: String,
    files: Map<String, String> = emptyMap(),
    links: Map<String, Path> = emptyMap(),
    flowFile: (FlowFile) -> FlowFile = { it },
): List<Diagnostic> = inWorkspace(files + (FLOW_FILE to flow), links) { workspace ->
    try {
        Maestro3FlowExecutor().readFlow(flowFile(FlowFile(workspace.resolve(FLOW_FILE), workspace)))
        emptyList()
    } catch (invalid: InvalidFlowException) {
        invalid.diagnostics
    }
}

/**
 * What `readFlow` gives for a flow. A flow that does not load throws `InvalidFlowException`. The parameters are
 * those of [execute].
 */
fun read(
    flow: String,
    files: Map<String, String> = emptyMap(),
    links: Map<String, Path> = emptyMap(),
    flowFile: (FlowFile) -> FlowFile = { it },
): FlowInfo = inWorkspace(files + (FLOW_FILE to flow), links) { workspace ->
    Maestro3FlowExecutor().readFlow(flowFile(FlowFile(workspace.resolve(FLOW_FILE), workspace)))
}

/**
 * Makes a folder of real files, gives it to [use], and deletes it afterwards. A test of file access uses it for
 * its workspace, and for a folder outside the workspace that a link or a path points at.
 *
 * @param files the text of each file, by path from the folder with `/` between segments.
 * @param links symbolic links to make, by path from the folder, each to the path it points at.
 */
fun <T> inWorkspace(files: Map<String, String>, links: Map<String, Path> = emptyMap(), use: (root: Path) -> T): T {
    val temp = TempFileHandler()
    val root = temp.createTempDirectory("maestro3-test").toPath()
    try {
        writeFiles(root, files)
        links.forEach { (path, target) ->
            val link = root.resolve(path)
            Files.createDirectories(link.parent)
            Files.createSymbolicLink(link, target)
        }
        return use(root)
    } finally {
        // The handler deletes through a link to a folder, so the links go first.
        links.keys.forEach { Files.deleteIfExists(root.resolve(it)) }
        temp.close()
    }
}

/**
 * Writes [files] under [root], each with its common indent taken off, making the folders they need. It writes
 * through the root's own filesystem, so the root can be one in memory.
 *
 * @param files the text of each file, by path from [root] with `/` between segments.
 */
fun writeFiles(root: Path, files: Map<String, String>) {
    files.forEach { (path, text) ->
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, text.trimIndent())
    }
}

/** One summary per `StepFinished`, in the order the steps started, with a step that never started last. */
private fun summaries(events: List<FlowEvent>): List<StepSummary> {
    val started = events.filterIsInstance<StepStarted>()
    val order = started.withIndex().associate { (index, event) -> event.stepId to index }
    val descriptions = started.associate { it.stepId to it.description }

    return events.filterIsInstance<StepFinished>()
        .sortedBy { order[it.stepId] ?: Int.MAX_VALUE }
        .map { finished ->
            val description = descriptions[finished.stepId] ?: "step ${finished.stepId}, which never started"
            when (val outcome = finished.outcome) {
                is StepOutcome.Passed -> StepSummary(description, Ended.Passed)
                is StepOutcome.Skipped -> StepSummary(description, Ended.Skipped)
                is StepOutcome.Warned -> StepSummary(description, Ended.Warned, outcome.failure.code)
                is StepOutcome.Failed -> StepSummary(description, Ended.Failed, outcome.failure.code)
            }
        }
}

/**
 * Every file, folder and link under [root] by its path from it: a file as its bytes, a folder as the word, and
 * a link as where it points. A link is not followed.
 */
private fun snapshot(root: Path): Map<String, String> =
    Files.walk(root).use { paths ->
        paths.filter { it != root }.toList().associate { path ->
            root.relativize(path).joinToString("/") to when {
                Files.isSymbolicLink(path) -> "link to ${Files.readSymbolicLink(path)}"
                Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) -> "directory"
                else -> "file ${Files.readAllBytes(path).joinToString(" ")}"
            }
        }
    }

/**
 * Keeps every event and every step's evidence, and tells [onEvent] about each event once it is kept.
 *
 * @param onEvent called in the execution's own coroutine, before the listener returns.
 */
private class CollectingListener(private val onEvent: (FlowEvent) -> Unit) : FlowListener, StepEvidenceListener {
    private val received = CopyOnWriteArrayList<FlowEvent>()
    private val evidenceByStep = ConcurrentHashMap<Int, StepEvidence>()

    val events: List<FlowEvent>
        get() = received.toList()

    val evidence: Map<Int, StepEvidence>
        get() = evidenceByStep.toMap()

    private fun keep(event: FlowEvent) {
        received += event
        onEvent(event)
    }

    override suspend fun onFlowStarted(event: FlowStarted) = keep(event)

    override suspend fun onStepStarted(event: StepStarted) = keep(event)

    override suspend fun onStepFinished(event: StepFinished) = keep(event)

    override suspend fun onArtifactWritten(event: ArtifactWritten) = keep(event)

    override suspend fun onFlowFinished(event: FlowFinished) = keep(event)

    override suspend fun onStepEvidence(flowId: String, stepId: Int, evidence: StepEvidence) {
        evidenceByStep[stepId] = evidence
    }
}

private const val FLOW_FILE = "flow.yaml"
private const val OUTPUT_PARENT = "bundle"
private const val OUTPUT_DIR = "$OUTPUT_PARENT/output"
private const val LIMIT_MS = 30_000L
private const val MS_PER_SECOND = 1_000
