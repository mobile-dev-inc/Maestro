package maestro.flowrunner

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal class FlowSuiteRunnerTest {

    private val runner: FlowSuiteRunner = SequentialFlowSuiteRunner()

    private val optionsAskedFor = mutableListOf<String>()

    @Test
    fun `the ordered flows run first, in order, and the other flows after them`() {
        val executor = ScriptedFlowExecutor()

        val result = run(FlowSuite(orderedFlows = flows("second", "first"), otherFlows = flows("a", "b")), executor)

        assertThat(executor.executions.map { it.flowId })
            .containsExactly("second.yaml", "first.yaml", "a.yaml", "b.yaml").inOrder()
        assertThat(result.flows.map { it.flowId }).containsExactly("second.yaml", "first.yaml", "a.yaml", "b.yaml").inOrder()
        assertThat(result.allPassed).isTrue()
    }

    @Test
    fun `every flow runs on the one device`() {
        val executor = ScriptedFlowExecutor()

        run(FlowSuite(orderedFlows = flows("first"), otherFlows = flows("a", "b")), executor)

        assertThat(executor.executions.map { it.device }).containsExactly(DEVICE, DEVICE, DEVICE)
    }

    @Test
    fun `an ordered flow that fails stops the rest of the ordered flows, and the other flows still run`() {
        val executor = ScriptedFlowExecutor(mapOf("second.yaml" to Script.Ends(Verdict.Failed, FAILURE)))
        val suite = FlowSuite(
            orderedFlows = flows("first", "second", "third", "fourth"),
            orderedFlowsContinueOnFailure = false,
            otherFlows = flows("a", "b"),
        )

        val result = run(suite, executor)

        assertThat(executor.executions.map { it.flowId })
            .containsExactly("first.yaml", "second.yaml", "a.yaml", "b.yaml").inOrder()
        assertThat(result.flows.map { it.summary() }).containsExactly(
            "first.yaml: Passed",
            "second.yaml: Failed",
            "third.yaml: not run",
            "fourth.yaml: not run",
            "a.yaml: Passed",
            "b.yaml: Passed",
        ).inOrder()
        assertThat(result.allPassed).isFalse()
    }

    @Test
    fun `any verdict but passed stops the rest of the ordered flows`() {
        val executor =
            ScriptedFlowExecutor(mapOf("first.yaml" to Script.Ends(Verdict.Errored, DeviceUnavailable(FailureCodes.DEVICE_UNAVAILABLE, "Gone"))))

        val result =
            run(FlowSuite(orderedFlows = flows("first", "second"), orderedFlowsContinueOnFailure = false), executor)

        assertThat(result.flows.map { it.summary() }).containsExactly("first.yaml: Errored", "second.yaml: not run").inOrder()
    }

    @Test
    fun `with continue on failure, the ordered flows after a failure still run`() {
        val executor = ScriptedFlowExecutor(mapOf("first.yaml" to Script.Ends(Verdict.Failed, FAILURE)))
        val suite =
            FlowSuite(orderedFlows = flows("first", "second"), orderedFlowsContinueOnFailure = true, otherFlows = flows("a"))

        val result = run(suite, executor)

        assertThat(result.flows.map { it.summary() })
            .containsExactly("first.yaml: Failed", "second.yaml: Passed", "a.yaml: Passed").inOrder()
        assertThat(result.allPassed).isFalse()
    }

    @Test
    fun `a failure among the other flows stops nothing`() {
        val executor = ScriptedFlowExecutor(mapOf("a.yaml" to Script.Ends(Verdict.Failed, FAILURE)))
        val suite =
            FlowSuite(orderedFlows = flows("first"), orderedFlowsContinueOnFailure = false, otherFlows = flows("a", "b"))

        val result = run(suite, executor)

        assertThat(result.flows.map { it.summary() })
            .containsExactly("first.yaml: Passed", "a.yaml: Failed", "b.yaml: Passed").inOrder()
    }

    @Test
    fun `an empty suite runs nothing and passes`() {
        val listener = RecordingSuiteListener()

        val result = run(FlowSuite(), ScriptedFlowExecutor(), listener)

        assertThat(result).isEqualTo(FlowSuiteResult(emptyList()))
        assertThat(result.allPassed).isTrue()
        assertThat(listener.events).containsExactly(SuiteStarted(emptyList()), SuiteFinished(result)).inOrder()
    }

    @Test
    fun `SuiteStarted is first, the executor's events follow unchanged and in order, and SuiteFinished is last`() {
        val executor = ScriptedFlowExecutor(mapOf("a.yaml" to Script.Ends(Verdict.Failed, FAILURE)))
        val listener = RecordingSuiteListener()
        val suite = FlowSuite(orderedFlows = flows("first"), otherFlows = flows("a"))

        val result = run(suite, executor, listener)

        assertThat(executor.sent).hasSize(8)
        assertThat(listener.events).containsExactlyElementsIn(
            listOf(SuiteStarted(flows("first", "a"))) + executor.sent + listOf(SuiteFinished(result)),
        ).inOrder()
    }

    @Test
    fun `every listener gets every event`() {
        val executor = ScriptedFlowExecutor()
        val first = RecordingSuiteListener()
        val second = RecordingSuiteListener()

        runBlocking {
            runner.run(FlowSuite(otherFlows = flows("a", "b")), executor, DEVICE, ::optionsFor, listOf(first, second))
        }

        assertThat(first.events).hasSize(10)
        assertThat(second.events).containsExactlyElementsIn(first.events).inOrder()
    }

    @Test
    fun `the options are asked for once for each flow, just before it executes, and the execution gets them`() {
        val executor = ScriptedFlowExecutor()
        val asked = mutableListOf<String>()
        val optionsFor = { flowFile: FlowFile ->
            asked.add("${flowFile.id} after ${executor.executions.size} executions")
            FlowOptions(env = mapOf("FLOW" to flowFile.id), outputDir = Path("/output/${flowFile.id}"))
        }

        runBlocking {
            runner.run(FlowSuite(orderedFlows = flows("first"), otherFlows = flows("a", "b")), executor, DEVICE, optionsFor)
        }

        assertThat(asked).containsExactly("first.yaml after 0 executions", "a.yaml after 1 executions", "b.yaml after 2 executions").inOrder()
        assertThat(executor.executions.map { it.options.outputDir }).containsExactly(
            Path("/output/first.yaml"),
            Path("/output/a.yaml"),
            Path("/output/b.yaml"),
        ).inOrder()
        assertThat(executor.executions.map { it.options.env }).containsExactly(
            mapOf("FLOW" to "first.yaml"),
            mapOf("FLOW" to "a.yaml"),
            mapOf("FLOW" to "b.yaml"),
        ).inOrder()
    }

    @Test
    fun `no options are asked for a flow that is not run`() {
        val executor = ScriptedFlowExecutor(mapOf("first.yaml" to Script.Ends(Verdict.Failed, FAILURE)))

        run(FlowSuite(orderedFlows = flows("first", "second"), orderedFlowsContinueOnFailure = false, otherFlows = flows("a")), executor)

        assertThat(optionsAskedFor).containsExactly("first.yaml", "a.yaml").inOrder()
    }

    @Test
    fun `a flow that is in the suite twice is executed twice, with options asked for each and an entry for each`() {
        val executor = ScriptedFlowExecutor()
        val listener = RecordingSuiteListener()
        val suite =
            FlowSuite(orderedFlows = flows("first", "first"), orderedFlowsContinueOnFailure = false, otherFlows = flows("a", "b", "a"))

        val result = run(suite, executor, listener)

        val expected = listOf("first.yaml", "first.yaml", "a.yaml", "b.yaml", "a.yaml")
        assertThat(executor.executions.map { it.flowId }).containsExactlyElementsIn(expected).inOrder()
        assertThat(optionsAskedFor).containsExactlyElementsIn(expected).inOrder()
        assertThat(result.flows.map { it.summary() }).containsExactlyElementsIn(expected.map { "$it: Passed" }).inOrder()
        assertThat(listener.events.first()).isEqualTo(SuiteStarted(flows("first", "first", "a", "b", "a")))
    }

    @Test
    fun `a flow that is among the ordered flows twice and fails the first time is not run the second time`() {
        val executor = ScriptedFlowExecutor(mapOf("first.yaml" to Script.Ends(Verdict.Failed, FAILURE)))
        val suite =
            FlowSuite(orderedFlows = flows("first", "first"), orderedFlowsContinueOnFailure = false, otherFlows = flows("first"))

        val result = run(suite, executor)

        assertThat(result.flows.map { it.summary() })
            .containsExactly("first.yaml: Failed", "first.yaml: not run", "first.yaml: Failed").inOrder()
    }

    @Test
    fun `a listener that throws from SuiteStarted changes nothing, and the other listeners still get the event`() {
        val failing = RecordingSuiteListener(failsOn = { it is SuiteStarted })
        val other = RecordingSuiteListener()

        val result = run(FlowSuite(otherFlows = flows("a")), ScriptedFlowExecutor(), failing, other)

        assertThat(result.flows.map { it.summary() }).containsExactly("a.yaml: Passed")
        assertThat(other.events.first()).isEqualTo(SuiteStarted(flows("a")))
        assertThat(failing.events).containsExactlyElementsIn(other.events).inOrder()
    }

    @Test
    fun `a listener that throws from SuiteFinished changes nothing, and the other listeners still get the event`() {
        val failing = RecordingSuiteListener(failsOn = { it is SuiteFinished })
        val other = RecordingSuiteListener()

        val result = run(FlowSuite(otherFlows = flows("a")), ScriptedFlowExecutor(), failing, other)

        assertThat(result.allPassed).isTrue()
        assertThat(other.events.last()).isEqualTo(SuiteFinished(result))
    }

    @Test
    fun `a listener that throws from an executor's event changes nothing, and the other listeners still get every event`() {
        val executor = ScriptedFlowExecutor()
        val failing = RecordingSuiteListener(failsOn = { it is FlowStarted || it is FlowFinished })
        val other = RecordingSuiteListener()

        val result =
            run(FlowSuite(orderedFlows = flows("first"), orderedFlowsContinueOnFailure = false, otherFlows = flows("a")), executor, failing, other)

        assertThat(result.flows.map { it.summary() }).containsExactly("first.yaml: Passed", "a.yaml: Passed").inOrder()
        assertThat(other.events).containsExactlyElementsIn(
            listOf(SuiteStarted(flows("first", "a"))) + executor.sent + listOf(SuiteFinished(result)),
        ).inOrder()
    }

    @Test
    fun `an entry carries the flow, its name as the execution gave it, the verdict, the failure and a duration`() {
        val executor = ScriptedFlowExecutor(mapOf("a.yaml" to Script.Ends(Verdict.Failed, FAILURE)))

        val result = run(FlowSuite(otherFlows = flows("a", "b")), executor)

        val failed = result.flows[0] as FlowResult.Executed
        assertThat(failed.flowFile).isEqualTo(flow("a"))
        assertThat(failed.flowId).isEqualTo("a.yaml")
        assertThat(failed.name).isEqualTo("Flow a.yaml")
        assertThat(failed.verdict).isEqualTo(Verdict.Failed)
        assertThat(failed.failure).isEqualTo(FAILURE)
        assertThat(failed.duration).isAtLeast(Duration.ZERO)
        val passed = result.flows[1] as FlowResult.Executed
        assertThat(passed.verdict).isEqualTo(Verdict.Passed)
        assertThat(passed.failure).isNull()
    }

    @Test
    fun `a flow that does not load is an entry named after its file`() {
        val invalid = FlowInvalid(FailureCodes.FLOW_INVALID, "The flow does not load")
        val executor = ScriptedFlowExecutor(mapOf("feature/broken.yaml" to Script.DoesNotLoad(invalid)))

        val result = run(FlowSuite(otherFlows = flows("feature/broken", "a")), executor)

        val broken = result.flows[0] as FlowResult.Executed
        assertThat(broken.name).isEqualTo("broken")
        assertThat(broken.verdict).isEqualTo(Verdict.Failed)
        assertThat(broken.failure).isEqualTo(invalid)
        assertThat(result.flows[1].summary()).isEqualTo("a.yaml: Passed")
    }

    @Test
    fun `all passed means every flow was executed and passed`() {
        fun executed(verdict: Verdict) = FlowResult.Executed(
            flow("a"), "a", verdict,
            FAILURE.takeIf {
                verdict != Verdict.Passed
            },
            1.seconds
        )

        assertThat(FlowSuiteResult(listOf(executed(Verdict.Passed), executed(Verdict.Passed))).allPassed).isTrue()
        assertThat(FlowSuiteResult(listOf(executed(Verdict.Passed), executed(Verdict.Failed))).allPassed).isFalse()
        assertThat(FlowSuiteResult(listOf(executed(Verdict.Errored))).allPassed).isFalse()
        assertThat(FlowSuiteResult(listOf(executed(Verdict.Cancelled))).allPassed).isFalse()
        assertThat(FlowSuiteResult(listOf(executed(Verdict.Passed), FlowResult.NotRun(flow("b")))).allPassed).isFalse()
    }

    @Test
    fun `a cancel stops the run, marks the flows after it not run, sends SuiteFinished and is rethrown`() {
        val executor = ScriptedFlowExecutor(mapOf("second.yaml" to Script.WaitsUntilCancelled))
        val listener = RecordingSuiteListener()
        val suite = FlowSuite(orderedFlows = flows("first", "second", "third"), otherFlows = flows("a"))
        var thrown: Throwable? = null
        var returned: FlowSuiteResult? = null

        runBlocking {
            withTimeout(30.seconds) {
                val run = launch {
                    try {
                        returned = runner.run(suite, executor, DEVICE, ::optionsFor, listOf(listener))
                    } catch (e: CancellationException) {
                        thrown = e
                        throw e
                    }
                }
                executor.waiting.await()
                run.cancelAndJoin()
            }
        }

        assertThat(thrown).isInstanceOf(CancellationException::class.java)
        assertThat(returned).isNull()
        assertThat(executor.executions.map { it.flowId }).containsExactly("first.yaml", "second.yaml").inOrder()
        val finished = listener.events.last() as SuiteFinished
        assertThat(finished.result.flows.map { it.summary() }).containsExactly(
            "first.yaml: Passed",
            "second.yaml: Cancelled",
            "third.yaml: not run",
            "a.yaml: not run",
        ).inOrder()
        val cancelled = finished.result.flows[1] as FlowResult.Executed
        assertThat(cancelled.failure).isInstanceOf(Cancelled::class.java)
        assertThat(cancelled.name).isEqualTo("Flow second.yaml")
        assertThat(finished.result.allPassed).isFalse()
        // The executor's own last event came through before the runner's.
        assertThat(listener.events[listener.events.size - 2]).isInstanceOf(FlowFinished::class.java)
    }

    @Test
    fun `an executor that throws gives an errored entry with an internal error, and the run goes on`() {
        val executor =
            ScriptedFlowExecutor(mapOf("a.yaml" to Script.Throws(IllegalArgumentException("The executor broke"))))
        val listener = RecordingSuiteListener()

        val result = run(FlowSuite(otherFlows = flows("a", "b")), executor, listener)

        val errored = result.flows[0] as FlowResult.Executed
        assertThat(errored.verdict).isEqualTo(Verdict.Errored)
        assertThat(errored.failure).isInstanceOf(InternalError::class.java)
        assertThat(errored.failure?.code).isEqualTo(FailureCodes.INTERNAL_ERROR)
        assertThat(errored.failure?.message).contains("The executor broke")
        assertThat(errored.failure?.detail).contains("IllegalArgumentException")
        assertThat(errored.name).isEqualTo("a")
        assertThat(result.flows[1].summary()).isEqualTo("b.yaml: Passed")
        assertThat(result.allPassed).isFalse()
        assertThat(listener.events.last()).isEqualTo(SuiteFinished(result))
    }

    @Test
    fun `an executor that throws in an ordered flow stops the rest of the ordered flows like any failure`() {
        val executor =
            ScriptedFlowExecutor(mapOf("first.yaml" to Script.Throws(IllegalArgumentException("The executor broke"))))

        val result =
            run(FlowSuite(orderedFlows = flows("first", "second"), orderedFlowsContinueOnFailure = false, otherFlows = flows("a")), executor)

        assertThat(result.flows.map { it.summary() })
            .containsExactly("first.yaml: Errored", "second.yaml: not run", "a.yaml: Passed").inOrder()
    }

    @Test
    fun `an executor that throws a cancellation when nobody cancelled the run is an errored entry, and the run goes on`() {
        val executor =
            ScriptedFlowExecutor(mapOf("a.yaml" to Script.Throws(CancellationException("The executor's own timeout"))))

        val result = run(FlowSuite(otherFlows = flows("a", "b")), executor)

        assertThat(result.flows.map { it.summary() }).containsExactly("a.yaml: Errored", "b.yaml: Passed").inOrder()
    }

    @Test
    fun `when the options cannot be given the run ends with that exception, and SuiteFinished still fires`() {
        val listener = RecordingSuiteListener()
        val optionsFor = { flowFile: FlowFile ->
            check(flowFile.id != "b.yaml") { "No output folder for b.yaml" }
            optionsFor(flowFile)
        }

        val error = assertThrows<IllegalStateException> {
            runBlocking {
                runner.run(FlowSuite(otherFlows = flows("a", "b", "c")), ScriptedFlowExecutor(), DEVICE, optionsFor, listOf(listener))
            }
        }

        assertThat(error).hasMessageThat().isEqualTo("No output folder for b.yaml")
        val finished = listener.events.last() as SuiteFinished
        assertThat(finished.result.flows.map { it.summary() })
            .containsExactly("a.yaml: Passed", "b.yaml: not run", "c.yaml: not run").inOrder()
    }

    private fun run(suite: FlowSuite, executor: ScriptedFlowExecutor, vararg listeners: FlowSuiteListener): FlowSuiteResult =
        runBlocking { runner.run(suite, executor, DEVICE, ::optionsFor, listeners.toList()) }

    private fun optionsFor(flowFile: FlowFile): FlowOptions {
        optionsAskedFor.add(flowFile.id)
        return FlowOptions(env = emptyMap(), outputDir = ROOT.resolve("output"))
    }

    private fun flows(vararg names: String): List<FlowFile> = names.map(::flow)

    private fun flow(name: String) = FlowFile(path = ROOT.resolve("$name.yaml"), workspaceRoot = ROOT)

    private fun FlowResult.summary(): String = when (this) {
        is FlowResult.Executed -> "$flowId: $verdict"
        is FlowResult.NotRun -> "$flowId: not run"
    }

    private companion object {
        const val DEVICE = "the device"
        val ROOT: Path = Path("/workspace")
        val FAILURE = ExpectationFailed(FailureCodes.EXPECTATION_FAILED, "The button is not visible")
    }
}
