package maestro.flowexecutor.contract

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.nio.file.Paths
import java.time.Instant

class FlowListenerTest {

    @Test
    fun `a listener that overrides nothing accepts all five events`() {
        val listener = object : FlowListener {}
        val now = Instant.EPOCH
        val file = Paths.get("/ws/flow.yaml")
        val result = FlowExecutionResult(verdict = Verdict.Passed, failure = null, outputs = emptyList())

        runBlocking {
            listener.onFlowStarted(FlowStarted("flow.yaml", "flow", emptyList(), null, now))
            listener.onStepStarted(
                StepStarted("flow.yaml", StepIds.of(1), null, "commands.0", "tapOn", "Tap on Login", file, 1, now),
            )
            listener.onStepFinished(
                StepFinished("flow.yaml", StepIds.of(1), StepOutcome.Passed, null, emptyList(), now),
            )
            listener.onOutputWritten(
                OutputWritten("flow.yaml", StepIds.of(1), OutputKinds.SCREENSHOT, Paths.get("/out/a.png")),
            )
            listener.onFlowFinished(FlowFinished("flow.yaml", result, now))
        }
    }
}
