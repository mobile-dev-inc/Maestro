package maestro.flow.contract.conformance

import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import maestro.flow.contract.Cancelled
import maestro.flow.contract.CommandInfo
import maestro.flow.contract.FlowEvent
import maestro.flow.contract.FlowExecutionResult
import maestro.flow.contract.FlowFile
import maestro.flow.contract.FlowFinished
import maestro.flow.contract.FlowInfo
import maestro.flow.contract.FlowInvalid
import maestro.flow.contract.FlowListener
import maestro.flow.contract.FlowOptions
import maestro.flow.contract.FlowStarted
import maestro.flow.contract.InvalidFlowException
import maestro.flow.contract.OutputWritten
import maestro.flow.contract.StepFinished
import maestro.flow.contract.StepIds
import maestro.flow.contract.StepStarted
import maestro.flow.contract.Verdict
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The rules every flow executor follows, as tests. An executor runs the suite against itself by subclassing
 * this class and supplying a [ConformanceHarness].
 *
 * The suite executes the harness's flow for each [ConformanceScenario] and asserts only on the events the
 * executor sends, the results it returns and what `readFlow` says. It never reads flow text or the device.
 *
 * Before a rule is checked, the suite checks that the scenario's flow did what the scenario asks. A flow
 * that does not is reported as a failure that starts with the scenario's name, so a mistake in a harness is
 * not mistaken for a broken rule.
 */
abstract class FlowExecutorConformanceTest<Device> {

    /** The executor under test and its flows. The suite calls this once per execution. */
    protected abstract fun harness(): ConformanceHarness<Device>

    @field:TempDir
    protected lateinit var tempDir: Path

    private var executionCount = 0

    @Test
    fun `steps pair up`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            val started = mutableSetOf<String>()
            val finished = mutableSetOf<String>()
            for (event in execution.events) {
                if (event is StepStarted) {
                    assertWithMessage("${execution.scenario}: step id ${event.stepId} starts twice")
                        .that(started.add(event.stepId)).isTrue()
                }
                if (event is StepFinished) {
                    assertWithMessage("${execution.scenario}: StepFinished for ${event.stepId} has no earlier StepStarted")
                        .that(started).contains(event.stepId)
                    assertWithMessage("${execution.scenario}: step id ${event.stepId} finishes twice")
                        .that(finished.add(event.stepId)).isTrue()
                }
            }
            assertWithMessage("${execution.scenario}: the steps that finished are not the steps that started")
                .that(finished).containsExactlyElementsIn(started)
        }
    }

    @Test
    fun `step ids increase`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            val sequence = execution.stepsStarted.map { StepIds.sequenceOf(it.stepId) }
            assertWithMessage("${execution.scenario}: the sequence numbers of the step ids, in the order the steps started")
                .that(sequence).isInStrictOrder()
        }
    }

    @Test
    fun `flow finished always fires`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            assertWithMessage("${execution.scenario}: the number of FlowFinished events")
                .that(execution.flowsFinished).hasSize(1)
            assertWithMessage("${execution.scenario}: the last event")
                .that(execution.events.last()).isInstanceOf(FlowFinished::class.java)
            if (execution.result != null) {
                assertWithMessage("${execution.scenario}: the result FlowFinished carries is the one execute returned")
                    .that(execution.flowsFinished.single().result).isEqualTo(execution.result)
            }
        }
    }

    @Test
    fun `flow finished fires after a cancel`() {
        val execution = execute(ConformanceScenario.WaitsUntilCancelled)

        val last = execution.events.lastOrNull()
        assertWithMessage("The last event of a cancelled execution").that(last).isInstanceOf(FlowFinished::class.java)
        val result = (last as FlowFinished).result
        assertWithMessage("The verdict FlowFinished carries after a cancel").that(result.verdict).isEqualTo(Verdict.Cancelled)
        assertWithMessage("The failure FlowFinished carries after a cancel").that(result.failure).isInstanceOf(Cancelled::class.java)
    }

    @Test
    fun `a flow that does not load still finishes`() {
        val execution = execute(ConformanceScenario.DoesNotLoad)

        assertWithMessage("FlowStarted events for a flow that does not load")
            .that(execution.events.filterIsInstance<FlowStarted>()).isEmpty()
        assertWithMessage("The number of FlowFinished events for a flow that does not load")
            .that(execution.flowsFinished).hasSize(1)
        val result = execution.flowsFinished.single().result
        assertWithMessage("The verdict of a flow that does not load").that(result.verdict).isEqualTo(Verdict.Failed)
        assertWithMessage("The failure of a flow that does not load").that(result.failure).isInstanceOf(FlowInvalid::class.java)
        assertWithMessage("The diagnostics of a flow that does not load")
            .that((result.failure as FlowInvalid).diagnostics).isNotEmpty()
    }

    @Test
    fun `a throwing listener does not change the verdict`() {
        for (scenario in listOf(ConformanceScenario.Passes, ConformanceScenario.SecondStepFails)) {
            val undisturbed = execute(scenario)
            val disturbed = run(scenario, withThrowingListener = true)

            assertWithMessage("$scenario: what execute threw when a listener throws from every method")
                .that(disturbed.thrown).isNull()
            assertWithMessage("$scenario: the verdict when a listener throws from every method")
                .that(disturbed.result?.verdict).isEqualTo(undisturbed.verdict)
        }
    }

    @Test
    fun `execute returns a result for a failed execution`() {
        for (execution in listOf(ConformanceScenario.SecondStepFails, ConformanceScenario.DoesNotLoad).map { execute(it) }) {
            assertWithMessage("${execution.scenario}: what execute threw for an execution that fails")
                .that(execution.thrown).isNull()
            assertWithMessage("${execution.scenario}: the result execute returned").that(execution.result).isNotNull()
        }
    }

    @Test
    fun `execute rethrows a cancellation`() {
        val execution = execute(ConformanceScenario.WaitsUntilCancelled)

        assertWithMessage("What execute returned after it was cancelled. It must rethrow the cancellation instead")
            .that(execution.result).isNull()
        assertWithMessage("What execute threw after it was cancelled")
            .that(execution.thrown).isInstanceOf(CancellationException::class.java)
    }

    @Test
    fun `command ids match between readFlow and execute`() {
        val scenarios = listOf(
            ConformanceScenario.Passes,
            ConformanceScenario.SecondStepFails,
            ConformanceScenario.LoopOfThreePasses,
            ConformanceScenario.SubflowUsedTwice,
        )
        for (execution in scenarios.map { execute(it) }) {
            val executor = harness().executor
            val ids = commandIds(executor.readFlow(execution.flowFile))

            assertWithMessage("${execution.scenario}: the command ids of a second readFlow, against those of the first")
                .that(commandIds(executor.readFlow(execution.flowFile))).containsExactlyElementsIn(ids).inOrder()
            assertWithMessage("${execution.scenario}: the command ids readFlow gives").that(ids).containsNoDuplicates()
            assertWithMessage("${execution.scenario}: the command ids execute reported, which readFlow must give too")
                .that(ids).containsAtLeastElementsIn(execution.stepsStarted.map { it.commandId }.distinct())
        }
    }

    @Test
    fun `a loop gives one step per pass with the command's id`() {
        val execution = execute(ConformanceScenario.LoopOfThreePasses)

        val stepsPerCommand = execution.stepsStarted.groupingBy { it.commandId }.eachCount()
        assertWithMessage("The number of steps each command id has. The command inside the loop must have three")
            .that(stepsPerCommand.values).contains(LOOP_PASSES)
    }

    @Test
    fun `a subflow used twice gives two sets of command ids`() {
        val execution = execute(ConformanceScenario.SubflowUsedTwice)

        val subflows = harness().executor.readFlow(execution.flowFile).commands.mapNotNull { it.subflow }
        assertWithMessage("The top-level commands that run a subflow file").that(subflows).hasSize(2)
        val (first, second) = subflows.map { commandIds(it).toSet() }
        assertWithMessage("The command ids under the first use of the subflow").that(first).isNotEmpty()
        assertWithMessage("The command ids under the second use of the subflow").that(second).isNotEmpty()
        assertWithMessage("The command ids the two uses of the subflow share").that(first intersect second).isEmpty()

        val executed = execution.stepsStarted.map { it.commandId }.toSet()
        assertWithMessage("The steps reported for the first use of the subflow").that(executed intersect first).isNotEmpty()
        assertWithMessage("The steps reported for the second use of the subflow").that(executed intersect second).isNotEmpty()
    }

    /** One execution of a scenario's flow: what the listener saw, and what `execute` returned or threw. */
    private class Execution(
        val scenario: ConformanceScenario,
        val flowFile: FlowFile,
        val events: List<FlowEvent>,
        val result: FlowExecutionResult?,
        val thrown: Throwable?,
    ) {
        val stepsStarted: List<StepStarted> get() = events.filterIsInstance<StepStarted>()
        val flowsFinished: List<FlowFinished> get() = events.filterIsInstance<FlowFinished>()

        /** The verdict `execute` returned, or the one `FlowFinished` carried when `execute` threw. */
        val verdict: Verdict? get() = (result ?: flowsFinished.lastOrNull()?.result)?.verdict
    }

    /** Executes a scenario's flow and checks that the flow did what the scenario asks. */
    private fun execute(scenario: ConformanceScenario): Execution =
        run(scenario, withThrowingListener = false).also { checkScenario(it) }

    private fun run(scenario: ConformanceScenario, withThrowingListener: Boolean): Execution {
        val harness = harness()
        val flowFile = writeFlow(scenario, harness.flow(scenario))
        val options = FlowOptions(env = emptyMap(), outputDir = newDirectory("output"))
        val recorder = RecordingFlowListener()
        val listeners = if (withThrowingListener) listOf(ThrowingListener, recorder) else listOf(recorder)
        val call: suspend () -> FlowExecutionResult = {
            harness.executor.execute(flowFile, harness.device(), options, listeners)
        }
        val outcome = if (scenario == ConformanceScenario.WaitsUntilCancelled) {
            cancelDuringFirstStep(recorder, call)
        } else {
            runBlocking { runCatching { call() } }
        }
        return Execution(scenario, flowFile, recorder.events, outcome.getOrNull(), outcome.exceptionOrNull())
    }

    /** Starts the execution, waits for its first step to start, cancels it, and waits for it to end. */
    private fun cancelDuringFirstStep(
        recorder: RecordingFlowListener,
        call: suspend () -> FlowExecutionResult,
    ): Result<FlowExecutionResult> = runBlocking {
        // The execution is not a child of this runBlocking, so an executor that ignores the cancel fails the
        // test after a bounded wait instead of hanging it.
        val scope = CoroutineScope(Dispatchers.Default)
        val outcome = CompletableDeferred<Result<FlowExecutionResult>>()
        val job = scope.launch { outcome.complete(runCatching { call() }) }

        val firstStepStarted = withTimeoutOrNull(WAIT_LIMIT) {
            while (recorder.events.none { it is StepStarted } && !outcome.isCompleted) delay(POLL_INTERVAL)
        }
        if (firstStepStarted == null) {
            scope.cancel()
            fail("$WAITS: no StepStarted arrived within $WAIT_LIMIT")
        }
        if (outcome.isCompleted) {
            fail("$WAITS: the harness's flow must wait in its first step until the suite cancels it, but the execution ended by itself")
        }

        job.cancel()
        if (withTimeoutOrNull(WAIT_LIMIT) { job.join() } == null) {
            fail("$WAITS: the execution did not end within $WAIT_LIMIT of being cancelled")
        }
        outcome.await()
    }

    private fun checkScenario(execution: Execution) {
        val scenario = execution.scenario
        when (scenario) {
            ConformanceScenario.Passes,
            ConformanceScenario.LoopOfThreePasses,
            ConformanceScenario.SubflowUsedTwice,
            -> checkVerdict(execution, Verdict.Passed, "pass")
            ConformanceScenario.SecondStepFails -> checkVerdict(execution, Verdict.Failed, "fail at its second step")
            ConformanceScenario.DoesNotLoad -> {
                val readFailure = runCatching { harness().executor.readFlow(execution.flowFile) }.exceptionOrNull()
                if (readFailure !is InvalidFlowException) {
                    fail("${scenario.label}: the harness's flow must not load, but readFlow did not throw InvalidFlowException")
                }
            }
            // The cancel itself checks this scenario: see cancelDuringFirstStep.
            ConformanceScenario.WaitsUntilCancelled -> Unit
        }
    }

    /**
     * An execution that reported no verdict at all broke a rule, and the rule's own test says so. Only a verdict
     * that is there and wrong points at the harness's flow.
     */
    private fun checkVerdict(execution: Execution, expected: Verdict, mustDo: String) {
        val verdict = execution.verdict ?: return
        if (verdict != expected) {
            fail("${execution.scenario.label}: the harness's flow must $mustDo, but its verdict was $verdict")
        }
    }

    /** Every command id in a flow, in the order written: hooks, commands, and what is inside each command. */
    private fun commandIds(flow: FlowInfo): List<String> =
        (flow.onFlowStart + flow.commands + flow.onFlowComplete).flatMap { commandIds(it) }

    private fun commandIds(command: CommandInfo): List<String> =
        listOf(command.id) + command.children.flatMap { commandIds(it) } + command.subflow?.let { commandIds(it) }.orEmpty()

    private fun writeFlow(scenario: ConformanceScenario, flow: ScenarioFlow): FlowFile {
        val root = newDirectory("workspace")
        for ((relativePath, text) in flow.files) {
            val file = root.resolve(relativePath)
            Files.createDirectories(file.parent)
            Files.writeString(file, text)
        }
        if (flow.main !in flow.files) {
            fail("${scenario.label}: the harness's flow names ${flow.main} as its main file, but its files are ${flow.files.keys}")
        }
        return FlowFile(path = root.resolve(flow.main), workspaceRoot = root)
    }

    private fun newDirectory(name: String): Path {
        executionCount += 1
        return Files.createDirectories(tempDir.resolve("$name-$executionCount"))
    }

    private val ConformanceScenario.label: String get() = "Scenario `$name`"

    /** A listener that throws from every method. */
    private object ThrowingListener : FlowListener {
        override suspend fun onFlowStarted(event: FlowStarted) = error("This listener throws on purpose")

        override suspend fun onStepStarted(event: StepStarted) = error("This listener throws on purpose")

        override suspend fun onStepFinished(event: StepFinished) = error("This listener throws on purpose")

        override suspend fun onOutputWritten(event: OutputWritten) = error("This listener throws on purpose")

        override suspend fun onFlowFinished(event: FlowFinished) = error("This listener throws on purpose")
    }

    private companion object {
        val WAIT_LIMIT = 30.seconds
        val POLL_INTERVAL = 10.milliseconds
        const val LOOP_PASSES = 3
        val WAITS = "Scenario `${ConformanceScenario.WaitsUntilCancelled}`"
    }
}
