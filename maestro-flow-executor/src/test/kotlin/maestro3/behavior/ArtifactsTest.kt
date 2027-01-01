package maestro.flowexecutor.maestro3.behavior

import com.fasterxml.jackson.databind.ObjectMapper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.awaitCancellation
import maestro.flowexecutor.conformance.Bundle
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FailureCodes.INTERNAL_ERROR
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.Ended.Failed
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.behavior.Ended.Warned
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ARTIFACT_NAME_INVALID
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.TakeScreenshotStep
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import maestro.flowexecutor.maestro3.executor.ArtifactWriter
import maestro.flowexecutor.maestro3.interpreter.ArtifactSink
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind
import maestro.utils.artifacts.ArtifactManifest
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.system.measureNanoTime

/** What an execution leaves in its output directory, what `manifest.json` says of it, and what is announced. */
class ArtifactsTest {

    @Test
    fun `takeScreenshot writes its file and announces it with the step id`() {
        val flow = """
            appId: com.example
            ---
            - takeScreenshot: home
        """

        val execution = execute(flow)

        assertThat(execution.steps).containsExactly(StepSummary("takeScreenshot home", Passed))
        assertThat(execution.outputFiles).contains("takeScreenshot/home.png")
        val announced = ArtifactWritten("flow.yaml", 0, ArtifactKind.TAKE_SCREENSHOT, "takeScreenshot/home.png")
        val screenshots = execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.TAKE_SCREENSHOT }
        assertThat(screenshots).containsExactly(announced)
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
        assertThat(execution.events.indexOf(announced)).isLessThan(execution.events.lastIndex)
    }

    @Test
    fun `a takeScreenshot name used again gets a numbered file, and each file is announced once`() {
        val flow = """
            appId: com.example
            ---
            - takeScreenshot: home
            - takeScreenshot: home
            - takeScreenshot: home
        """

        val execution = execute(flow)

        assertThat(execution.outputFiles).containsAtLeast("takeScreenshot/home.png", "takeScreenshot/home-2.png", "takeScreenshot/home-3.png")
        val screenshots = execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.TAKE_SCREENSHOT }
        assertThat(screenshots).containsExactly(
            ArtifactWritten("flow.yaml", 0, ArtifactKind.TAKE_SCREENSHOT, "takeScreenshot/home.png"),
            ArtifactWritten("flow.yaml", 1, ArtifactKind.TAKE_SCREENSHOT, "takeScreenshot/home-2.png"),
            ArtifactWritten("flow.yaml", 2, ArtifactKind.TAKE_SCREENSHOT, "takeScreenshot/home-3.png"),
        ).inOrder()
        assertThat(execution.manifest!!.entries.single { it.kind == ArtifactKind.TAKE_SCREENSHOT }.count).isEqualTo(3)
    }

    /**
     * `../x` leaves the command's folder and stays in the output directory. `../../x` would leave the output
     * directory too, and land where `outsideOutput` sees it. Neither may be written.
     */
    @Test
    fun `a takeScreenshot name that leaves its folder fails the step`() {
        listOf("../x", "../../x").forEach { name ->
            val flow = """
                appId: com.example
                ---
                - takeScreenshot: $name
            """

            val execution = execute(flow)

            assertThat(execution.steps).containsExactly(StepSummary("takeScreenshot $name", Failed, ARTIFACT_NAME_INVALID))
            assertThat(execution.failure).isInstanceOf(FlowInvalid::class.java)
            assertThat(execution.verdict).isEqualTo(Verdict.Failed)
            assertThat(execution.outsideOutput).isEmpty()
            assertThat(execution.outputFiles.filter { it.endsWith("x.png") }).isEmpty()
            assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.TAKE_SCREENSHOT }).isEmpty()
        }
    }

    /** The collector's own check of a name a command gives: it has to name a file, which nothing, a folder and `.` do not. */
    @Test
    fun `a takeScreenshot name that names no file fails the step`() {
        listOf("\"\"", "shots/", ".", "${'$'}{'shots/'}").forEach { name ->
            val flow = """
                appId: com.example
                ---
                - takeScreenshot: $name
            """

            val execution = execute(flow)

            assertThat(execution.steps.map { it.outcome to it.failureCode }).containsExactly(Failed to ARTIFACT_NAME_INVALID)
            assertThat(execution.failure).isInstanceOf(FlowInvalid::class.java)
            assertThat(execution.verdict).isEqualTo(Verdict.Failed)
            assertThat(execution.outputFiles.filter { it.startsWith("takeScreenshot") }).isEmpty()
            assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.TAKE_SCREENSHOT }).isEmpty()
        }
    }

    @Test
    fun `a failed takeScreenshot fails the flow unless it is optional`() {
        val flow = """
            appId: com.example
            ---
            - takeScreenshot: a
        """
        val optionalFlow = """
            appId: com.example
            ---
            - takeScreenshot:
                name: a
                optional: true
        """
        val notFound = StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched"))

        val execution = execute(flow, FakeDevice(TakeScreenshotStep("a") to notFound))
        val optional = execute(optionalFlow, FakeDevice(TakeScreenshotStep("a") to notFound))

        assertThat(execution.steps).containsExactly(StepSummary("takeScreenshot a", Failed, ELEMENT_NOT_FOUND))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(execution.failure).isEqualTo(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched"))
        assertThat(optional.steps).containsExactly(StepSummary("takeScreenshot a", Warned, ELEMENT_NOT_FOUND))
        assertThat(optional.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `the manifest is written after a pass, a failure, a cancel and a flow that does not load`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val notLoading = """
            appId: com.example
            ---
            - explode
        """
        val failing = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        val cancel = Cancel()
        val cancelling = FakeDevice {
            cancel.now()
            awaitCancellation()
        }

        val passed = execute(flow)
        val failed = execute(flow, failing)
        val cancelled = execute(flow, cancelling, cancel = cancel)
        val notLoaded = execute(notLoading)

        assertThat(passed.verdict).isEqualTo(Verdict.Passed)
        assertThat(passed.manifest).isNotNull()
        assertThat(failed.verdict).isEqualTo(Verdict.Failed)
        assertThat(failed.manifest).isNotNull()
        assertThat(cancelled.rethrewCancellation).isTrue()
        assertThat(cancelled.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(cancelled.manifest).isNotNull()
        assertThat(notLoaded.failure).isInstanceOf(FlowInvalid::class.java)
        assertThat(notLoaded.manifest).isNotNull()
    }

    @Test
    fun `the result's artifacts is the manifest on disk`() {
        val flow = """
            appId: com.example
            ---
            - takeScreenshot: a
        """

        val execution = execute(flow)

        assertThat(execution.manifest).isNotNull()
        assertThat(execution.manifest?.entries?.map { it.kind }).contains(ArtifactKind.TAKE_SCREENSHOT)
        assertThat(execution.returned?.artifacts).isEqualTo(execution.manifest)
        val sentWithFlowFinished = execution.events.filterIsInstance<FlowFinished>().map { it.result.artifacts }
        assertThat(sentWithFlowFinished).containsExactly(execution.manifest)
    }

    /**
     * The cancel comes from another thread after a wait of any length up to what the flow takes, so over many
     * executions it lands at every moment of a write: before the file is listed, while its bytes are written,
     * and before it is announced.
     */
    @Test
    fun `a cancel at any moment leaves every takeScreenshot file both listed and announced`() {
        val flow = "appId: com.example\n---\n" + (1..SCREENSHOTS).joinToString("\n") { "- takeScreenshot: shot-$it" }
        val uncancelledNanos = measureNanoTime { execute(flow) }

        repeat(CANCELLED_EXECUTIONS) {
            val cancel = Cancel()
            val canceller = thread {
                LockSupport.parkNanos(Random.nextLong(uncancelledNanos))
                runCatching { cancel.now() }
            }

            val execution = execute(flow, cancel = cancel)
            canceller.join()

            val announced = execution.events.filterIsInstance<ArtifactWritten>().filter { it.kind == ArtifactKind.TAKE_SCREENSHOT }.map { it.relativePath }
            val written = execution.outputFiles.filter { it.startsWith("takeScreenshot/") }
            val listed = execution.manifest!!.entries.filter { it.kind == ArtifactKind.TAKE_SCREENSHOT }.sumOf { it.count ?: 1 }
            assertThat(announced).containsExactlyElementsIn(written)
            assertThat(listed).isEqualTo(written.size)
        }
    }

    /** Written through the real writer, before the manifest, as what captures a step's screen writes them. */
    @Test
    fun `a step's screenshot and its hierarchy go to the folders the bundle keeps for them`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """

        val execution = execute(
            flow,
            ports = { built ->
                (built.artifacts as ArtifactWriter).beforeManifest {
                    built.artifacts.write(0, ArtifactKind.SCREENSHOT, ArtifactFormat.PNG, "step-000", PNG_1X1)
                    built.artifacts.write(0, ArtifactKind.SCREEN_HIERARCHY, ArtifactFormat.JSON, "step-000", "{}".toByteArray())
                }
                built
            },
        )

        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(execution.outputFiles).containsAtLeast("screenshots/step-000.png", "screen-hierarchy/step-000.json")
        assertThat(execution.events).containsAtLeast(
            ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREENSHOT, "screenshots/step-000.png"),
            ArtifactWritten("flow.yaml", 0, ArtifactKind.SCREEN_HIERARCHY, "screen-hierarchy/step-000.json"),
        )
        val manifest = execution.manifest!!
        assertThat(Bundle.entryListing(manifest, "screenshots/step-000.png")).isNotNull()
        assertThat(Bundle.entryListing(manifest, "screen-hierarchy/step-000.json")).isNotNull()
    }

    @Test
    fun `a file of a kind the executor does not write is refused by throwing, and the manifest is still written`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """

        val execution = execute(
            flow,
            ports = { built ->
                (built.artifacts as ArtifactWriter).beforeManifest {
                    built.artifacts.write(null, ArtifactKind.COMMAND_METADATA, ArtifactFormat.JSON, "commands", "[]".toByteArray())
                }
                built
            },
        )

        assertThat(execution.failure?.code).isEqualTo(INTERNAL_ERROR)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.manifest?.entries?.filter { it.kind == ArtifactKind.COMMAND_METADATA }).isEmpty()
    }

    /** A file stands where the folder for the command's files would go, so the screenshot cannot be written. */
    @Test
    fun `a takeScreenshot file that cannot be written fails the step as an InternalError, and is not announced`() {
        val flow = """
            appId: com.example
            ---
            - takeScreenshot: home
        """

        val execution = execute(flow, options = { it.also { given -> Files.write(given.outputDir.resolve("takeScreenshot"), byteArrayOf()) } })

        assertThat(execution.steps).containsExactly(StepSummary("takeScreenshot home", Failed, INTERNAL_ERROR))
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.TAKE_SCREENSHOT }).isEmpty()
        assertThat(execution.manifest).isNotNull()
    }

    /** The sink is the real artifact writer, asked to finish twice: what a teardown that finishes it again sees. */
    @Test
    fun `finishing the artifacts twice writes the log once and gives the same manifest`() {
        val flow = """
            appId: com.example
            ---
            - takeScreenshot: a
        """
        val manifests = mutableListOf<ArtifactManifest>()
        class FinishedTwice(private val real: ArtifactSink) : ArtifactSink by real {
            override suspend fun finish(): ArtifactManifest {
                manifests += real.finish()
                manifests += real.finish()
                return manifests.last()
            }
        }

        val execution = execute(flow, ports = { it.copy(artifacts = FinishedTwice(it.artifacts)) })

        assertThat(execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.MAESTRO_LOG })
            .containsExactly(ArtifactWritten("flow.yaml", null, ArtifactKind.MAESTRO_LOG, "logs/maestro.log"))
        assertThat(manifests).hasSize(2)
        assertThat(manifests[1]).isSameInstanceAs(manifests[0])
        assertThat(execution.returned?.artifacts).isEqualTo(execution.manifest)
    }

    @Test
    fun `the manifest names the published schema`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """

        val execution = execute(flow)

        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(execution.manifestJson).isNotNull()
        assertThat(ObjectMapper().readTree(execution.manifestJson).path("\$schema").asText()).isEqualTo(ArtifactManifest.SCHEMA_URL)
    }

    @Test
    fun `every file in the output directory is listed`() {
        val flow = """
            appId: com.example
            ---
            - takeScreenshot: a
            - tapOn: B
        """
        val device = FakeDevice(
            TapOnStep(element(text = "B")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.manifest).isNotNull()
        val manifest = execution.manifest!!
        val files = execution.outputFiles - "manifest.json"
        assertThat(files).containsAtLeast("takeScreenshot/a.png", "logs/maestro.log")
        assertThat(files.filter { Bundle.entryListing(manifest, it) == null }).isEmpty()
        val entriesWithNoFile = manifest.entries.filter { entry ->
            val under = files.filter { it.startsWith("${entry.relativePath}/") }
            if (entry.count == null) entry.relativePath !in files else under.isEmpty() || under.size != entry.count
        }
        assertThat(entriesWithNoFile).isEmpty()
    }

    @Test
    fun `the workspace is never written to`() {
        val flow = """
            appId: com.example
            ---
            - takeScreenshot: a
            - tapOn: B
        """
        val device = FakeDevice(
            TapOnStep(element(text = "B")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("takeScreenshot a", Passed),
            StepSummary("""tapOn "B"""", Failed, ELEMENT_NOT_FOUND),
        ).inOrder()
        assertThat(execution.outputFiles).containsAtLeast("manifest.json", "takeScreenshot/a.png", "logs/maestro.log")
        assertThat(execution.workspaceUnchanged).isTrue()
    }

    @Test
    fun `no commands json is written`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn: B
        """
        val device = FakeDevice(
            TapOnStep(element(text = "B")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "A"""", Passed),
            StepSummary("""tapOn "B"""", Failed, ELEMENT_NOT_FOUND),
        ).inOrder()
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.outputFiles.filter { it.substringAfterLast('/') == "commands.json" }).isEmpty()
        assertThat(execution.manifest?.entries?.filter { it.kind == ArtifactKind.COMMAND_METADATA }).isEmpty()
    }

    @Test
    fun `a flow that does not load sends FlowFinished and no FlowStarted`() {
        val flow = """
            appId: com.example
            ---
            - explode
        """

        val execution = execute(flow)

        assertThat(execution.events.filterIsInstance<FlowStarted>()).isEmpty()
        assertThat(execution.events.dropLast(1))
            .containsExactly(ArtifactWritten("flow.yaml", null, ArtifactKind.MAESTRO_LOG, "logs/maestro.log"))
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(execution.failure).isInstanceOf(FlowInvalid::class.java)
        assertThat((execution.failure as FlowInvalid).diagnostics).isNotEmpty()
    }

    @Test
    fun `the log is listed and announced before FlowFinished`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """

        val execution = execute(flow)

        val announced = ArtifactWritten("flow.yaml", null, ArtifactKind.MAESTRO_LOG, "logs/maestro.log")
        val logs = execution.events.filter { it is ArtifactWritten && it.kind == ArtifactKind.MAESTRO_LOG }
        assertThat(logs).containsExactly(announced)
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
        assertThat(execution.events.indexOf(announced)).isLessThan(execution.events.lastIndex)
        assertThat(execution.manifest?.entries?.filter { it.kind == ArtifactKind.MAESTRO_LOG }?.map { it.relativePath })
            .containsExactly("logs/maestro.log")
    }
}

private const val SCREENSHOTS = 30
private const val CANCELLED_EXECUTIONS = 150
