package maestro.flowexecutor.maestro2

import com.google.common.truth.Truth.assertThat
import maestro.ai.AIPredictionEngine
import maestro.ai.cloud.Defect
import maestro.flowexecutor.conformance.Bundle
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.Verdict
import maestro.utils.artifacts.ArtifactKind
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The AI commands, against an engine that answers what the test tells it to. */
class Maestro2AiCommandsTest {

    @TempDir
    lateinit var tempDir: Path

    private val workspace by lazy { TestWorkspace(tempDir) }

    private class ScriptedEngine(private val defects: List<Defect> = emptyList(), private val text: String = "") : AIPredictionEngine {
        val assertionsAsked = mutableListOf<String>()
        override suspend fun findDefects(screen: ByteArray): List<Defect> = defects
        override suspend fun performAssertion(screen: ByteArray, assertion: String): Defect? {
            assertionsAsked += assertion
            return defects.firstOrNull()
        }
        override suspend fun extractText(screen: ByteArray, query: String): String = text
    }

    private fun executor(engine: AIPredictionEngine?) =
        Maestro2FlowExecutor(lookupTimeoutMs = 0, optionalLookupTimeoutMs = 0, aiPredictionEngine = engine)

    private val assertWithAi by lazy {
        workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - assertWithAI:
                assertion: A login button is visible
                optional: false
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
            relativePath = "assert-with-ai.yaml",
        )
    }

    @Test
    fun `an assertWithAI the engine rejects fails its step with the engine's reasoning, and its screenshot is listed and announced`() {
        val engine = ScriptedEngine(defects = listOf(Defect("assertion", "There is only a greeting on the screen")))

        val ran = Executions.execute(workspace, assertWithAi, executor = executor(engine))

        assertThat(engine.assertionsAsked).containsExactly("A login button is visible")
        assertThat(ran.result?.verdict).isEqualTo(Verdict.Failed)
        val failure = ran.failure("/commands/1")
        assertThat(failure).isInstanceOf(ExpectationFailed::class.java)
        assertThat(failure.code).isEqualTo("expectation_failed")
        assertThat(failure.message).contains("A login button is visible")
        assertThat(failure.message).contains("There is only a greeting on the screen")
        assertThat(ran.result?.failure).isSameInstanceAs(failure)
        assertThat(ran.commandIds).containsExactly("/commands/0", "/commands/1").inOrder()
        assertAnalysisIsListedAndAnnounced(ran, stepId = ran.step("/commands/1").stepId)
    }

    @Test
    fun `an assertNoDefectsWithAI that finds defects fails its step with each defect's reasoning`() {
        val engine =
            ScriptedEngine(defects = listOf(Defect("layout", "The title is cut off"), Defect("layout", "Two buttons overlap")))
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertNoDefectsWithAI:
                optional: false
            """,
        )

        val ran = Executions.execute(workspace, flow, executor = executor(engine))

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Failed)
        val failure = ran.failure("/commands/0")
        assertThat(failure).isInstanceOf(ExpectationFailed::class.java)
        assertThat(failure.message).contains("The title is cut off")
        assertThat(failure.message).contains("Two buttons overlap")
        assertAnalysisIsListedAndAnnounced(ran, stepId = 0)
    }

    /** An AI assertion is optional unless the flow says otherwise, so by default its failure is a warning. */
    @Test
    fun `an AI assertion left optional is Warned with the same failure, has its analysis, and the flow goes on`() {
        val engine = ScriptedEngine(defects = listOf(Defect("assertion", "There is only a greeting on the screen")))
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertWithAI:
                assertion: A login button is visible
            - assertNoDefectsWithAI
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        val ran = Executions.execute(workspace, flow, executor = executor(engine))

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        val warnings = listOf("/commands/0", "/commands/1").map { (ran.outcome(it) as StepOutcome.Warned).failure }
        assertThat(warnings.map { it::class }.toSet()).containsExactly(ExpectationFailed::class)
        assertThat(warnings.map { "There is only a greeting on the screen" in it.message }).containsExactly(true, true)
        assertThat(ran.outcome("/commands/2")).isEqualTo(StepOutcome.Passed)
        assertThat(ran.artifacts.filter { it.kind == ArtifactKind.AI_ANALYSIS }.map { it.stepId }).containsExactly(0, 1)
    }

    @Test
    fun `AI commands the engine accepts pass, and leave no analysis`() {
        val engine = ScriptedEngine(text = FakeDevices.VISIBLE_TEXT)
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertWithAI:
                assertion: A greeting is visible
            - assertNoDefectsWithAI
            - extractTextWithAI:
                query: The greeting
                outputVariable: greeting
            - assertVisible: ${'$'}{greeting}
            """,
        )

        val ran = Executions.execute(workspace, flow, executor = executor(engine))

        assertThat(ran.result?.failure).isNull()
        assertThat(
            ran.stepsFinished.map {
                it.outcome
            }
        ).containsExactly(StepOutcome.Passed, StepOutcome.Passed, StepOutcome.Passed, StepOutcome.Passed)
        assertThat(ran.artifacts.map { it.kind }).doesNotContain(ArtifactKind.AI_ANALYSIS)
    }

    @Test
    fun `without an engine and without a key an AI command fails as a flow that cannot be executed as written`() {
        val ran = Executions.execute(workspace, assertWithAi, executor = executor(engine = null))

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Failed)
        assertThat(ran.failure("/commands/1")).isInstanceOf(FlowInvalid::class.java)
    }

    private fun assertAnalysisIsListedAndAnnounced(ran: Ran, stepId: Int) {
        val announced = ran.artifacts.single { it.kind == ArtifactKind.AI_ANALYSIS }
        assertThat(announced.stepId).isEqualTo(stepId)
        assertThat(Files.size(ran.outputDir.resolve(announced.relativePath))).isGreaterThan(0L)
        val manifest = checkNotNull(ran.result).artifacts
        assertThat(manifest.entries.map { it.kind }).contains(ArtifactKind.AI_ANALYSIS)
        assertThat(Bundle.listedFiles(ran.outputDir, manifest)).contains(announced.relativePath)
        assertThat(Bundle.readManifest(ran.outputDir)).isEqualTo(manifest)
    }
}
