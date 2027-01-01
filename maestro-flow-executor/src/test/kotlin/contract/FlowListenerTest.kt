package maestro.flowexecutor.contract

import kotlinx.coroutines.runBlocking
import maestro.utils.artifacts.ArtifactKind
import maestro.utils.artifacts.ArtifactManifest
import org.junit.jupiter.api.Test
import java.nio.file.Paths
import java.time.Instant

class FlowListenerTest {

    @Test
    fun `a listener that overrides nothing accepts all five events`() {
        val listener = object : FlowListener {}
        val now = Instant.EPOCH
        val file = Paths.get("/ws/flow.yaml")
        val result = FlowExecutionResult(verdict = Verdict.Passed, failure = null, artifacts = ArtifactManifest())

        runBlocking {
            listener.onFlowStarted(FlowStarted("flow.yaml", "flow", emptyList(), null, now))
            listener.onStepStarted(
                StepStarted("flow.yaml", 0, null, "/commands/0", "tapOn", "Tap on Login", file, 1, now),
            )
            listener.onStepFinished(
                StepFinished("flow.yaml", 0, StepOutcome.Passed, null, emptyList(), now),
            )
            listener.onArtifactWritten(
                ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREENSHOT, "screenshots/step-001.png"),
            )
            listener.onFlowFinished(FlowFinished("flow.yaml", result, now))
        }
    }
}
