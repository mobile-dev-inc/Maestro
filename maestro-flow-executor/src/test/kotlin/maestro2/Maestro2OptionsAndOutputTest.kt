package maestro.flowexecutor.maestro2

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo
import com.github.tomakehurst.wiremock.junit5.WireMockTest
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import maestro.flowexecutor.conformance.Bundle
import maestro.flowexecutor.conformance.RecordingFlowListener
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import maestro.test.drivers.FakeDriver
import maestro.utils.artifacts.ArtifactKind
import maestro.utils.artifacts.BundleLayout
import org.apache.logging.log4j.LogManager
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** What each option does to an execution, what an execution writes and where, and the workspace root check. */
@WireMockTest
class Maestro2OptionsAndOutputTest {

    @TempDir
    lateinit var tempDir: Path

    private val workspace by lazy { TestWorkspace(tempDir) }

    @Test
    fun `lines executes only the top-level commands that start on them, with their ids and without the hooks`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            env:
              GREETING: ${FakeDevices.VISIBLE_TEXT}
            onFlowStart:
              - assertVisible: Not on the screen
            onFlowComplete:
              - assertVisible: Not on the screen
            ---
            - assertVisible: Not on the screen
            - assertVisible: ${'$'}{GREETING}
            - repeat:
                times: 2
                commands:
                  - assertVisible: ${'$'}{GREETING}
            - assertVisible: Not on the screen
            """,
        )

        val ran = Executions.execute(workspace, flow) { it.copy(lines = 10..11) }

        // The flow's env still applies, and the ids are those of the whole flow, so they match what readFlow gives.
        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ran.commandIds)
            .containsExactly("/commands/1", "/commands/2", "/commands/2/subcommands/0", "/commands/2/subcommands/0").inOrder()
        assertThat(ran.stepsStarted.map { it.startLine }).containsExactly(10, 11, 14, 14).inOrder()
        assertThat(Executions.executor().readFlow(flow).commands.map { it.id to it.startLine })
            .containsExactly("/commands/0" to 9, "/commands/1" to 10, "/commands/2" to 11, "/commands/3" to 15).inOrder()
    }

    @Test
    fun `lines that hold no command execute nothing, and the flow passes`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: Not on the screen
            """,
        )

        val ran = Executions.execute(workspace, flow) { it.copy(lines = 40..50) }

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ran.stepsStarted).isEmpty()
        assertThat(ran.flowStarted).hasSize(1)
    }

    @Test
    fun `the env option is what the flow's scripts see, along with the flow's file name and not the shell's environment`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${'$'}{GREETING}
            - evalScript: ${'$'}{console.log(MAESTRO_FILENAME + ' ' + (typeof PATH))}
            """,
            relativePath = "flows/greeting.yaml",
        )

        val ran = Executions.execute(workspace, flow) { it.copy(env = mapOf("GREETING" to FakeDevices.VISIBLE_TEXT)) }

        assertThat(System.getenv("PATH")).isNotEmpty()
        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ran.step("/commands/0").description).contains(FakeDevices.VISIBLE_TEXT)
        assertThat(ran.finished(ran.step("/commands/1")).consoleOutput).containsExactly("greeting undefined")
    }

    @Test
    fun `the app id option is used when the flow's own is blank, and not when the flow has one`() {
        val blank = workspace.flow(
            """
            appId: ""
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
            relativePath = "blank.yaml",
        )
        val own = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
            relativePath = "own.yaml",
        )

        val withoutOption = Executions.execute(workspace, blank)
        val withOption = Executions.execute(workspace, blank) { it.copy(appId = "com.example.other") }
        val ownWithOption = Executions.execute(workspace, own) { it.copy(appId = "com.example.other") }

        assertThat(withoutOption.flowStarted.single().appId).isNull()
        assertThat(withOption.flowStarted.single().appId).isEqualTo("com.example.other")
        assertThat(withOption.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ownWithOption.flowStarted.single().appId).isEqualTo(FakeDevices.APP_ID)
    }

    @Test
    fun `without the capture switch a passed step has no screenshot and the screen is not recorded`() {
        val driver = FakeDevices.WaitingFakeDriver()

        val ran = Executions.execute(workspace, passingFlow(), FakeDevices.device(driver))

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ran.artifacts.map { it.kind }).containsNoneOf(ArtifactKind.SCREENSHOT, ArtifactKind.SCREEN_RECORDING)
        driver.assertNoEvent(FakeDriver.Event.StartRecording)
    }

    @Test
    fun `the capture switch adds a screenshot at every step, a recording of the screen and a screenshot when the flow ends`() {
        val driver = FakeDevices.WaitingFakeDriver()

        val ran = Executions.execute(workspace, passingFlow(), FakeDevices.device(driver)) {
            it.copy(captureFullArtifacts = true)
        }

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        val screenshots = ran.artifacts.filter { it.kind == ArtifactKind.SCREENSHOT }
        assertThat(screenshots.mapNotNull { it.stepId }).containsExactly(0, 1)
        for (screenshot in screenshots.filter { it.stepId != null }) {
            assertThat(Files.size(ran.outputDir.resolve(screenshot.relativePath))).isGreaterThan(0L)
            // The shot is of the screen before the command acts, and is announced once the step has started.
            val started = ran.events.indexOf(ran.stepsStarted.single { it.stepId == screenshot.stepId })
            assertThat(ran.events.indexOf(screenshot)).isGreaterThan(started)
        }
        // The screenshot of the screen when the flow ends belongs to no step.
        assertThat(
            screenshots.filter {
                it.stepId == null
            }.map { it.relativePath }
        ).containsExactly(BundleLayout.FINAL_SCREENSHOT)
        assertThat(ran.artifacts.map { it.kind }).contains(ArtifactKind.SCREEN_RECORDING)
        driver.assertHasEvent(FakeDriver.Event.StartRecording)
        assertThat(Bundle.readManifest(ran.outputDir)).isEqualTo(ran.result?.artifacts)
    }

    @Test
    fun `a flow that does not load leaves a manifest with no entries, and its diagnostics are in the result`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - back
            - explode: now
            """,
        )
        val driver = FakeDevices.WaitingFakeDriver()

        val ran = Executions.execute(workspace, flow, FakeDevices.device(driver))

        assertThat(ran.thrown).isNull()
        assertThat(ran.events.single()).isInstanceOf(FlowFinished::class.java)
        val result = checkNotNull(ran.result)
        assertThat(result.verdict).isEqualTo(Verdict.Failed)
        val failure = result.failure as FlowInvalid
        assertThat(failure.code).isEqualTo("flow_invalid")
        assertThat(failure.diagnostics.map { it.file to it.line }).containsExactly(flow.path to 4)
        assertThat(failure.diagnostics).isEqualTo(
            assertThrows<InvalidFlowException> {
                Executions.executor().readFlow(flow)
            }.diagnostics
        )
        assertThat(Bundle.filesIn(ran.outputDir)).containsExactly(Bundle.MANIFEST)
        assertThat(Bundle.readManifest(ran.outputDir)).isEqualTo(result.artifacts)
        assertThat(result.artifacts.entries).isEmpty()
        driver.assertNoInteraction()
    }

    /**
     * Compares three places an execution could write to by mistake, before and after: the workspace, the
     * directory the tests run in, and the folder beside the output directory. The system's temp directory is
     * not compared, because everything else on the machine writes there too. The flow holds no
     * `assertScreenshot`, which in `Orchestra` writes a temp file there.
     */
    @Test
    fun `an execution writes nothing to the workspace, the working directory or beside its output directory`() {
        workspace.write("scripts/print.js", "console.log('printed')")
        workspace.write(
            "sub.yaml",
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - takeScreenshot: inside the subflow
            """,
        )
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - launchApp
            - takeScreenshot: first
            - runScript: scripts/print.js
            - runFlow: sub.yaml
            - assertVisible:
                text: Not on the screen
                optional: true
            - assertVisible: Not on the screen
            """,
        )
        val workingDir = Path.of("").toAbsolutePath()
        val workspaceBefore = Bundle.snapshot(workspace.root)
        val workingDirBefore = namesIn(workingDir)

        val ran = Executions.execute(workspace, flow) { it.copy(captureFullArtifacts = true) }

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Failed)
        assertThat(ran.artifacts.map { it.kind }).containsAtLeast(
            ArtifactKind.SCREENSHOT,
            ArtifactKind.SCREEN_HIERARCHY,
            ArtifactKind.TAKE_SCREENSHOT,
            ArtifactKind.SCREEN_RECORDING,
            ArtifactKind.COMMAND_METADATA,
            ArtifactKind.MAESTRO_LOG,
        )
        assertThat(Bundle.snapshot(workspace.root)).isEqualTo(workspaceBefore)
        assertThat(namesIn(workingDir)).isEqualTo(workingDirBefore)
        assertThat(Files.list(ran.outputDir.parent).use { it.toList() }).containsExactly(ran.outputDir)
        assertThat(Bundle.pathsThatLeave(ran.outputDir)).isEmpty()
        // Everything in the directory is listed, and everything listed was announced once.
        assertThat(Bundle.listedFiles(ran.outputDir, checkNotNull(ran.result).artifacts) + Bundle.MANIFEST).isEqualTo(Bundle.filesIn(ran.outputDir))
        assertThat(
            ran.artifacts.map {
                it.relativePath
            }
        ).containsExactlyElementsIn(Bundle.filesIn(ran.outputDir) - Bundle.MANIFEST)
    }

    @Test
    fun `a file a command writes is announced with the step of that command`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            env:
              NAME: first
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - runFlow:
                env:
                  INNER: second
                commands:
                  - takeScreenshot: ${'$'}{INNER}
            - takeScreenshot: ${'$'}{NAME}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        val taken = ran.artifacts.filter { it.kind == ArtifactKind.TAKE_SCREENSHOT }
        // The commands the parser inserted for the two envs take sequence numbers in Orchestra and no step here.
        assertThat(taken.map { it.relativePath.substringAfterLast('/') to it.stepId }).containsExactly(
            "second.png" to ran.step("/commands/1/subcommands/0").stepId,
            "first.png" to ran.step("/commands/2").stepId,
        )
    }

    @Test
    fun `a subflow reference that leaves the workspace root does not load, directly or through a link`() {
        val outside = Files.createDirectories(tempDir.resolve("outside"))
        Files.writeString(outside.resolve("sub.yaml"), "appId: ${FakeDevices.APP_ID}\n---\n- back\n")
        Files.createSymbolicLink(workspace.root.resolve("link"), outside)
        val direct = workspace.flow("appId: ${FakeDevices.APP_ID}\n---\n- back\n- runFlow: ../outside/sub.yaml\n", "direct.yaml")
        val throughLink = workspace.flow("appId: ${FakeDevices.APP_ID}\n---\n- back\n- runFlow: link/sub.yaml\n", "through-link.yaml")
        val inside = workspace.flow("appId: ${FakeDevices.APP_ID}\n---\n- back\n", "inside.yaml")

        for (flow in listOf(direct, throughLink)) {
            val driver = FakeDevices.WaitingFakeDriver()

            val refused = assertThrows<InvalidFlowException> { Executions.executor().readFlow(flow) }
            val ran = Executions.execute(workspace, flow, FakeDevices.device(driver))

            assertWithMessage(flow.id).that(refused.diagnostics.single().file).isEqualTo(flow.path)
            assertWithMessage(flow.id).that(refused.diagnostics.single().line).isEqualTo(4)
            assertWithMessage(flow.id).that(ran.result?.verdict).isEqualTo(Verdict.Failed)
            assertWithMessage(flow.id).that((ran.result?.failure as FlowInvalid).diagnostics).isEqualTo(refused.diagnostics)
            assertWithMessage(flow.id).that(ran.flowStarted).isEmpty()
            driver.assertNoInteraction()
        }
        assertThat(Executions.executor().readFlow(inside).commands).hasSize(1)
    }

    @Test
    fun `a flow file outside the workspace root does not load, directly or through a link`() {
        val outside = Files.createDirectories(tempDir.resolve("outside"))
        val file = Files.writeString(outside.resolve("flow.yaml"), "appId: ${FakeDevices.APP_ID}\n---\n- back\n")
        val link = Files.createSymbolicLink(workspace.root.resolve("linked.yaml"), file)

        for (path in listOf(file, link)) {
            val refused =
                assertThrows<InvalidFlowException> { Executions.executor().readFlow(FlowFile(path, workspace.root)) }

            assertWithMessage("$path").that(refused.diagnostics.single().code).isEqualTo("flow-path-outside-workspace")
        }
    }

    @Test
    fun `a flow file that is a link to somewhere outside the workspace root is told where it really is`() {
        val outside = Files.createDirectories(tempDir.resolve("outside"))
        val file = Files.writeString(outside.resolve("flow.yaml"), "appId: ${FakeDevices.APP_ID}\n---\n- back\n")
        val link = Files.createSymbolicLink(workspace.root.resolve("linked.yaml"), file)

        val throughLink =
            assertThrows<InvalidFlowException> { Executions.executor().readFlow(FlowFile(link, workspace.root)) }
        val direct =
            assertThrows<InvalidFlowException> { Executions.executor().readFlow(FlowFile(file, workspace.root)) }

        assertThat(throughLink.diagnostics.single().message)
            .isEqualTo("The flow file $link is really at ${file.toRealPath()}, which is outside the workspace root ${workspace.root}")
        assertThat(direct.diagnostics.single().message)
            .isEqualTo("The flow file is outside the workspace root ${workspace.root}: $file")
    }

    @Test
    fun `a script's HTTP request goes through the proxy option`(proxy: WireMockRuntimeInfo) {
        proxy.wireMock.register(get(urlPathEqualTo("/greeting")).willReturn(aResponse().withBody("from the proxy")))
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - evalScript: ${'$'}{console.log(http.get('http://not-a-real-host.invalid/greeting').body)}
            """,
        )

        val ran = Executions.execute(workspace, flow) { it.copy(scriptHttpProxy = URI("http://localhost:${proxy.httpPort}")) }

        assertThat(ran.result?.failure).isNull()
        assertThat(ran.finished(ran.step("/commands/0")).consoleOutput).containsExactly("from the proxy")
        // Only a proxy is sent a request for a host that is not its own.
        proxy.wireMock.verifyThat(1, getRequestedFor(urlPathEqualTo("/greeting")).withHeader("Host", equalTo("not-a-real-host.invalid")))
    }

    @Test
    fun `a proxy option that cannot be used ends a flow that loads as Errored, before any command`() {
        val flow = passingFlow()
        val unusable =
            listOf("socks5://localhost:1080", "https://localhost:8080", "http://localhost", "localhost:8080", "http:///nowhere")

        for (uri in unusable) {
            val driver = FakeDevices.WaitingFakeDriver()

            val ran = Executions.execute(workspace, flow, FakeDevices.device(driver)) { it.copy(scriptHttpProxy = URI(uri)) }

            assertWithMessage(uri).that(ran.thrown).isNull()
            assertWithMessage(uri).that(ran.flowStarted).hasSize(1)
            assertWithMessage(uri).that(ran.stepsStarted).isEmpty()
            assertWithMessage(uri).that(ran.result?.verdict).isEqualTo(Verdict.Errored)
            val failure = ran.result?.failure
            assertWithMessage(uri).that(failure).isInstanceOf(InternalError::class.java)
            assertWithMessage(uri).that(failure?.message).contains(uri)
            assertWithMessage(uri).that(Bundle.readManifest(ran.outputDir)).isEqualTo(ran.result?.artifacts)
            driver.assertNoInteraction()
        }
    }

    @Test
    fun `a step that fails has its screenshot and hierarchy, and a passed step has none`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - assertVisible: Not on the screen
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.outcome("/commands/1")).isInstanceOf(StepOutcome.Failed::class.java)
        assertThat(
            ran.artifacts.filter {
                it.stepId == 1
            }.map { it.kind }
        ).containsExactly(ArtifactKind.SCREENSHOT, ArtifactKind.SCREEN_HIERARCHY)
        assertThat(ran.artifacts.filter { it.stepId == 0 }).isEmpty()
    }

    /**
     * `Orchestra` captures what the process logs into the flow's `maestro.log` while the flow executes. A
     * cancel must end that capture like any other end of a flow, or the next flow in the same JVM logs into
     * this one's bundle.
     */
    @Test
    fun `after a cancel during an onFlowComplete hook the flow's log is complete and nothing more is logged into it`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            onFlowComplete:
              - openLink: ${FakeDevices.LINK_THAT_NEVER_OPENS}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )
        val probe = LogManager.getLogger("maestro.flowexecutor.probe")
        // Shows that what the probe logs does reach the flow's log while the flow executes.
        val logsDuringTheFlow = object : FlowListener {
            override suspend fun onStepStarted(event: StepStarted) = probe.info("logged during the flow, at {}", event.commandId)
        }

        val ran = Executions.executeAndCancel(workspace, flow, "/onFlowComplete/0", listOf(logsDuringTheFlow))

        assertThat(ran.flowFinished.result.verdict).isEqualTo(Verdict.Cancelled)
        val log = ran.outputDir.resolve("logs/maestro.log")
        val sizeAtTheEnd = Files.size(log)
        assertThat(Files.readString(log)).contains("logged during the flow, at /onFlowComplete/0")
        assertThat(
            ran.flowFinished.result.artifacts.entries.single {
                it.kind == ArtifactKind.MAESTRO_LOG
            }.sizeBytes
        ).isEqualTo(sizeAtTheEnd)

        probe.info("logged after the flow was cancelled")

        assertThat(Files.size(log)).isEqualTo(sizeAtTheEnd)
        assertThat(Bundle.readManifest(ran.outputDir)).isEqualTo(ran.flowFinished.result.artifacts)
    }

    @Test
    @DisabledOnOs(OS.WINDOWS) // Takes a folder's permissions away, which POSIX file systems allow.
    fun `a folder in the output directory that cannot be read does not keep the execution from finishing`() {
        val doesNotLoad = workspace.flow("appId: ${FakeDevices.APP_ID}\n---\n- explode: now\n", "does-not-load.yaml")
        val outputDir = workspace.newOutputDir()
        val locked = Files.createDirectories(outputDir.resolve("screenshots"))
        Files.writeString(locked.resolve("step-001.png"), "hidden")
        Files.setPosixFilePermissions(locked, emptySet())
        val recorder = RecordingFlowListener(outputDir)

        val result = try {
            runBlocking {
                runCatching {
                    Executions.executor().execute(doesNotLoad, FakeDevices.device(), FlowOptions(emptyMap(), outputDir), listOf(recorder))
                }
            }
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"))
        }

        assertThat(result.exceptionOrNull()).isNull()
        assertThat(result.getOrNull()?.verdict).isEqualTo(Verdict.Failed)
        assertThat(result.getOrNull()?.failure).isInstanceOf(FlowInvalid::class.java)
        assertThat(recorder.events.last()).isInstanceOf(FlowFinished::class.java)
        // What could not be read is not listed. The manifest is still written and is what the result carries.
        assertThat(Bundle.readManifest(outputDir)).isEqualTo(result.getOrNull()?.artifacts)
        assertThat(result.getOrNull()?.artifacts?.entries).isEmpty()
    }

    private fun passingFlow() = workspace.flow(
        """
        appId: ${FakeDevices.APP_ID}
        ---
        - assertVisible: ${FakeDevices.VISIBLE_TEXT}
        - assertVisible: ${FakeDevices.VISIBLE_TEXT}
        """,
        relativePath = "passing.yaml",
    )

    /** The files under [dir], without what the build itself writes while tests run. */
    private fun namesIn(dir: Path): Set<String> = Files.walk(dir).use { paths ->
        paths.map {
            dir.relativize(it).toString()
        }.filter { !it.startsWith("build") && !it.startsWith(".gradle") }.toList().toSet()
    }
}
