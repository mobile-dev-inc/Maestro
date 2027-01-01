package maestro.flowexecutor.maestro2

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.CommandInfo
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.InvalidFlowException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** What `readFlow` says about a Maestro 2 flow, and how it refuses one that does not load. */
class Maestro2ReadFlowTest {

    @TempDir
    lateinit var tempDir: Path

    private val workspace by lazy { TestWorkspace(tempDir) }
    private val executor = Executions.executor()

    @Test
    fun `a flow with no name is named after its file, without the extension`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - back
            """,
            relativePath = "flows/check out.yaml",
        )

        assertThat(executor.readFlow(flow).name).isEqualTo("check out")
    }

    @Test
    fun `the name, tags, app id and properties are the config's, as written`() {
        val flow = workspace.flow(
            """
            appId: ${'$'}{APP_ID}
            name: Log in
            tags:
              - smoke
              - login
            properties:
              owner: payments
              priority: high
            ---
            - back
            """,
        )

        val info = executor.readFlow(flow)

        assertThat(info.name).isEqualTo("Log in")
        assertThat(info.tags).containsExactly("smoke", "login").inOrder()
        assertThat(info.appId).isEqualTo("\${APP_ID}")
        assertThat(info.properties).containsExactly("owner", "payments", "priority", "high")
        assertThat(info.warnings).isEmpty()
    }

    @Test
    fun `each command has its written name, its file and its lines`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            onFlowStart:
              - launchApp
            ---
            - tapOn: Log in
            - tapOn:
                text: Log in
                optional: true
            - { inputText: hello }
            - "back"
            - evalScript: ${'$'}{output.x = 1}
            - repeat:
                times: 2
                commands:
                  - scroll
            - retry:
                maxRetries: 1
                commands:
                  - hideKeyboard
            - runFlow:
                commands:
                  - assertNotVisible: Gone
            """,
        )

        val info = executor.readFlow(flow)

        assertThat(info.onFlowStart.map { it.name }).containsExactly("launchApp")
        assertThat(info.commands.map { it.name })
            .containsExactly("tapOn", "tapOn", "inputText", "back", "evalScript", "repeat", "retry", "runFlow").inOrder()
        assertThat(info.commands.map { it.startLine }).containsExactly(5, 6, 9, 10, 11, 12, 16, 20).inOrder()
        assertThat(info.commands[1].endLine).isEqualTo(8)
        assertThat(info.commands.map { it.file }.toSet()).containsExactly(flow.path)
        assertThat(info.commands.map { it.subcommands.map { inside -> inside.name } })
            .containsExactly(
                emptyList<String>(),
                emptyList<String>(),
                emptyList<String>(),
                emptyList<String>(),
                emptyList<String>(),
                listOf("scroll"),
                listOf("hideKeyboard"),
                listOf("assertNotVisible"),
            ).inOrder()
        assertThat(info.commands[5].subcommands.single().startLine).isEqualTo(15)
        assertThat(info.commands[0].description).isEqualTo("Tap on \"Log in\"")
    }

    @Test
    fun `a subflow is described as a flow of its own, with its hooks and the ids of this use of it`() {
        workspace.write(
            "shared/sub.yaml",
            """
            appId: ${FakeDevices.APP_ID}
            name: Shared steps
            tags:
              - shared
            env:
              INSIDE: value
            onFlowStart:
              - back
            onFlowComplete:
              - scroll
            ---
            - tapOn: One
            - tapOn: Two
            """,
        )
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runFlow: shared/sub.yaml
            - retry:
                file: shared/sub.yaml
            """,
        )

        val info = executor.readFlow(flow)

        val first = checkNotNull(info.commands[0].subflow)
        assertThat(info.commands[0].subcommands).isEmpty()
        assertThat(first.name).isEqualTo("Shared steps")
        assertThat(first.tags).containsExactly("shared")
        assertThat(first.onFlowStart.map { it.id }).containsExactly("/commands/0/subflow/onFlowStart/0")
        assertThat(
            first.commands.map {
                it.id
            }
        ).containsExactly("/commands/0/subflow/commands/0", "/commands/0/subflow/commands/1").inOrder()
        assertThat(first.onFlowComplete.map { it.id }).containsExactly("/commands/0/subflow/onFlowComplete/0")
        assertThat(first.commands.map { it.file }.toSet()).containsExactly(workspace.root.resolve("shared/sub.yaml"))
        assertThat(first.commands.map { it.startLine }).containsExactly(12, 13).inOrder()

        val second = checkNotNull(info.commands[1].subflow)
        assertThat(info.commands[1].name).isEqualTo("retry")
        assertThat(
            second.commands.map {
                it.id
            }
        ).containsExactly("/commands/1/subflow/commands/0", "/commands/1/subflow/commands/1").inOrder()
        assertThat(allIds(info)).containsNoDuplicates()
    }

    @Test
    fun `files lists every file the flow depends on, also through a subflow, and not the flow's own`() {
        workspace.write("scripts/setup.js", "output.ready = true")
        workspace.write("scripts/inner.js", "output.inner = true")
        workspace.write("media/picture.png", "not really a picture")
        workspace.write(
            "shared/inner.yaml",
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runScript: ../scripts/inner.js
            """,
        )
        workspace.write(
            "shared/sub.yaml",
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runFlow: inner.yaml
            """,
        )
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runScript: scripts/setup.js
            - runFlow: shared/sub.yaml
            - runFlow: shared/sub.yaml
            - addMedia:
                - media/picture.png
            """,
        )

        val info = executor.readFlow(flow)

        assertThat(info.files).containsExactly(
            workspace.root.resolve("scripts/setup.js"),
            workspace.root.resolve("shared/sub.yaml"),
            workspace.root.resolve("shared/inner.yaml"),
            workspace.root.resolve("scripts/inner.js"),
            workspace.root.resolve("media/picture.png"),
        )
        assertThat(info.commands[1].subflow?.files)
            .containsExactly(workspace.root.resolve("shared/inner.yaml"), workspace.root.resolve("scripts/inner.js"))
    }

    @Test
    fun `the text given with the flow file is what is read, not the file`() {
        val onDisk = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - back
            """,
        )
        val unsaved =
            FlowFile(onDisk.path, onDisk.workspaceRoot, "appId: ${FakeDevices.APP_ID}\nname: Unsaved\n---\n- scroll\n- scroll\n")

        val info = executor.readFlow(unsaved)

        assertThat(info.name).isEqualTo("Unsaved")
        assertThat(info.commands.map { it.name }).containsExactly("scroll", "scroll")
    }

    @Test
    fun `a flow with several problems is refused with all of them, each with its file and line`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - back
            - explode: now
            - tapOn: Fine
            - implode: later
            """,
        )

        val refused = assertThrows<InvalidFlowException> { executor.readFlow(flow) }

        assertThat(refused.diagnostics.map { it.line }).containsExactly(4, 6).inOrder()
        assertThat(refused.diagnostics.map { it.file }.toSet()).containsExactly(flow.path)
        for (diagnostic in refused.diagnostics) {
            assertThat(diagnostic.code).isNotEmpty()
            assertThat(diagnostic.message).isNotEmpty()
            assertThat(diagnostic.message).doesNotContain("\n")
        }
        assertThat(refused.diagnostics[0].message).contains("explode")
        assertThat(refused.diagnostics[1].message).contains("implode")
    }

    @Test
    fun `a problem in a subflow is reported in the subflow's file`() {
        val sub = workspace.write(
            "sub.yaml",
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - back
            - explode: now
            """,
        )
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runFlow: sub.yaml
            """,
        )

        val refused = assertThrows<InvalidFlowException> { executor.readFlow(flow) }

        assertThat(refused.diagnostics.map { it.file to it.line }).containsExactly(sub to 4)
    }

    @Test
    fun `a flow file that is not there is refused with a diagnostic, not an IO exception`() {
        val missing = FlowFile(workspace.root.resolve("missing.yaml"), workspace.root)

        val refused = assertThrows<InvalidFlowException> { executor.readFlow(missing) }

        assertThat(refused.diagnostics.single().code).isEqualTo("flow-file-unreadable")
        assertThat(refused.diagnostics.single().file).isEqualTo(missing.path)
    }

    @Test
    fun `reading a flow writes nothing and needs no device`() {
        workspace.write("sub.yaml", "appId: ${FakeDevices.APP_ID}\n---\n- back\n")
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runFlow: sub.yaml
            """,
        )
        val before = Files.walk(tempDir).use { it.toList() }

        executor.readFlow(flow)

        assertThat(Files.walk(tempDir).use { it.toList() }).containsExactlyElementsIn(before)
    }

    private fun allIds(flow: FlowInfo): List<String> = (flow.onFlowStart + flow.commands + flow.onFlowComplete).flatMap {
        allIds(it)
    }

    private fun allIds(command: CommandInfo): List<String> =
        listOf(command.id) + command.subcommands.flatMap { allIds(it) } + command.subflow?.let { allIds(it) }.orEmpty()
}
