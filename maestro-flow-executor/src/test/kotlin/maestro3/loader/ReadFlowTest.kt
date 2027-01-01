package maestro.flowexecutor.maestro3.loader

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.CommandInfo
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.maestro3.behavior.inWorkspace
import maestro.flowexecutor.maestro3.behavior.load
import maestro.flowexecutor.maestro3.behavior.read
import maestro.flowexecutor.maestro3.executor.Maestro3FlowExecutor
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path

/**
 * What `readFlow` says about a flow that loads. YAML text in, the contract's `FlowInfo` out.
 *
 * The flow is `flow.yaml`: the first line of the text is line 1. The workspace is gone when `read` returns, so a
 * path is compared by its file name.
 */
class ReadFlowTest {

    @Test
    fun `readFlow gives the three lists, subcommands and subflow`() {
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn: Start
            onFlowComplete:
              - tapOn: Clean up
              - tapOn: Done
            ---
            - repeat:
                times: 2
                commands:
                  - tapOn: Next
                  - tapOn: Back
            - retry:
                maxRetries: 1
                commands:
                  - tapOn: Submit
            - runFlow:
                commands:
                  - tapOn: One
                  - tapOn: Two
                  - tapOn: Three
            - runFlow: login.yaml
            - tapOn: Last
        """
        val login = """
            - inputText: hello
            - tapOn: Login
        """

        val info = read(flow, files = mapOf("login.yaml" to login))

        assertThat(info.onFlowStart.map { it.name }).containsExactly("tapOn")
        assertThat(info.onFlowComplete.map { it.name }).containsExactly("tapOn", "tapOn")
        val written = info.commands.map { command ->
            Triple(command.name, command.subcommands.size, command.subflow?.commands?.map { it.name })
        }
        assertThat(written)
            .containsExactly(
                Triple("repeat", 2, null),
                Triple("retry", 1, null),
                Triple("runFlow", 3, null),
                Triple("runFlow", 0, listOf("inputText", "tapOn")),
                Triple("tapOn", 0, null),
            )
            .inOrder()
    }

    @Test
    fun `command ids are JSON pointers by position`() {
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn: Start
            onFlowComplete:
              - tapOn: Done
            ---
            - repeat:
                times: 2
                commands:
                  - tapOn: Next
                  - tapOn: Back
            - runFlow: login.yaml
        """
        val login = """
            onFlowStart:
              - tapOn: Open
            ---
            - tapOn: Login
        """

        val info = read(flow, files = mapOf("login.yaml" to login))

        val written = listOf(
            info.onFlowStart.getOrNull(0),
            info.commands.getOrNull(0),
            info.commands.getOrNull(0)?.subcommands?.getOrNull(1),
            info.commands.getOrNull(1)?.subflow?.commands?.getOrNull(0),
            info.commands.getOrNull(1)?.subflow?.onFlowStart?.getOrNull(0),
            info.onFlowComplete.getOrNull(0),
        )
        assertThat(written.map { it?.id })
            .containsExactly(
                "/onFlowStart/0",
                "/commands/0",
                "/commands/0/subcommands/1",
                "/commands/1/subflow/commands/0",
                "/commands/1/subflow/onFlowStart/0",
                "/onFlowComplete/0",
            )
            .inOrder()
    }

    @Test
    fun `name falls back to the file name`() {
        val unnamed = """
            appId: com.example
            ---
            - tapOn: Login
        """
        val named = """
            appId: com.example
            name: Log in
            ---
            - tapOn: Login
        """

        assertThat(read(unnamed).name).isEqualTo("flow")
        assertThat(read(named).name).isEqualTo("Log in")
    }

    @Test
    fun `tags are reported as written`() {
        val flow = """
            appId: com.example
            tags:
              - smoke
              - login
            ---
            - tapOn: Login
        """

        assertThat(read(flow).tags).containsExactly("smoke", "login").inOrder()
    }

    /** The library ends a block of text at the start of the line after it. The command ends on the block's last line. */
    @Test
    fun `a command that ends in a block of text ends on the last line of the text`() {
        val flow = "appId: com.example\n---\n- inputText: |\n    first line\n    second line\n- tapOn:\n    text: Login\n"

        val info = read(flow)

        assertThat(info.commands.map { it.startLine to it.endLine }).containsExactly(3 to 5, 6 to 7).inOrder()
    }

    /** An alias is its anchor over again, and the library gives it no place of its own. */
    @Test
    fun `a command written as an alias reports the lines of its anchor`() {
        val flow = "appId: com.example\n---\n- &tap\n  tapOn: Login\n- inputText: hello\n- *tap\n"

        val info = read(flow)

        assertThat(info.commands.map { it.startLine to it.endLine }).containsExactly(3 to 4, 5 to 5, 3 to 4).inOrder()
    }

    @Test
    fun `a command reports its file and its first and last line`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: Login
                timeout: 3000
            - runFlow: sub.yaml
        """
        val sub = """
            - tapOn: First
            - assertVisible:
                text: Welcome
        """

        val info = read(flow, files = mapOf("sub.yaml" to sub))

        val inSubflow = info.commands.getOrNull(1)?.subflow?.commands.orEmpty()
        assertThat((info.commands + inSubflow).map { Triple(it.file.fileName.toString(), it.startLine, it.endLine) })
            .containsExactly(
                Triple("flow.yaml", 3, 5),
                Triple("flow.yaml", 6, 6),
                Triple("sub.yaml", 1, 1),
                Triple("sub.yaml", 2, 3),
            )
            .inOrder()
    }

    @Test
    fun `files lists every file the flow depends on, its subflows' included`() {
        val flow = """
            appId: com.example
            ---
            - runScript: top.js
            - runFlow: sub.yaml
        """
        val files = mapOf(
            "top.js" to "output.top = 1",
            "sub.yaml" to "- runScript: scripts/setup.js",
            "scripts/setup.js" to "output.setup = 1",
            "unused.yaml" to "- tapOn: Nobody",
        )

        val info = read(flow, files)

        // Whether a flow is one of the files it depends on is not said anywhere, so the flow file is left out of the comparison.
        val dependedOn = info.files.map { it.fileName.toString() }.filterNot { it == "flow.yaml" }
        assertThat(dependedOn).containsExactly("top.js", "sub.yaml", "setup.js")
    }

    @Test
    fun `a description as written keeps its script unevaluated`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{NAME}
        """

        assertThat(read(flow).commands.map { it.description }).containsExactly("inputText ${'$'}{NAME}")
    }

    @Test
    fun `an element is described by its text in quotes or by its keys, and a point by its two parts`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: Login
            - assertVisible:
                text: Welcome
                timeout: 100
                stable: false
            - tapOn:
                placeholder: Email
                id: submit
            - tapOn:
                visibleText: Login
            - tapOn:
                text: Login
                accessibilityLabel: Sign in
            - tapOn: ["7%", "12.5%"]
        """

        assertThat(read(flow).commands.map { it.description }).containsExactly(
            """tapOn "Login"""",
            """assertVisible "Welcome"""",
            "tapOn id: submit, placeholder: Email",
            "tapOn visibleText: Login",
            "tapOn text: Login, accessibilityLabel: Sign in",
            "tapOn 7%,12.5%",
        ).inOrder()
    }

    @Test
    fun `a script inside text is described as written, and the flow's app is not filled in`() {
        val flow = """
            appId: com.example
            ---
            - inputText: user ${'$'}{N}
            - launchApp: com.${'$'}{X}
            - launchApp
            - tapOn:
                id: ${'$'}{ID}
        """

        assertThat(read(flow).commands.map { it.description }).containsExactly(
            """inputText "user ${'$'}{N}"""",
            "launchApp com.${'$'}{X}",
            "launchApp",
            "tapOn id: ${'$'}{ID}",
        ).inOrder()
    }

    @Test
    fun `a command that holds commands or names a file is described by what it was given`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                commands:
                  - tapOn: One
            - runScript: set.js
            - repeat:
                times: 3
                commands:
                  - tapOn: Next
            - repeat:
                while:
                  visible: More
                commands:
                  - tapOn: More
            - repeat:
                times: ${'$'}{N}
                while:
                  visible: More
                commands:
                  - tapOn: More
            - retry:
                maxRetries: 2
                commands:
                  - tapOn: Submit
            - takeScreenshot: home
        """

        assertThat(read(flow, files = mapOf("set.js" to "output.a = 1")).commands.map { it.description }).containsExactly(
            "runFlow (inline)",
            "runScript set.js",
            "repeat 3 times",
            "repeat while",
            "repeat ${'$'}{N} times while",
            "retry up to 2 times",
            "takeScreenshot home",
        ).inOrder()
    }

    @Test
    fun `a description key is the whole description, as written`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                description: Open the menu
            - tapOn:
                text: A
                description: Open ${'$'}{MENU}
            - repeat:
                times: 2
                description: Twice
                commands:
                  - tapOn: Next
        """

        assertThat(read(flow).commands.map { it.description })
            .containsExactly("Open the menu", "Open ${'$'}{MENU}", "Twice")
            .inOrder()
    }

    @Test
    fun `text is used in place of the file, and the path need not exist`() {
        val onDisk = """
            appId: com.example
            ---
            - inputText: from the file
        """
        val text = """
            appId: com.example
            ---
            - tapOn: From the text
            - assertVisible: Welcome
        """

        val unsaved = { given: FlowFile ->
            FlowFile(given.workspaceRoot.resolve("unsaved.yaml"), given.workspaceRoot, text.trimIndent())
        }

        val info = read(onDisk, flowFile = unsaved)

        assertThat(info.commands.map { it.name }).containsExactly("tapOn", "assertVisible").inOrder()
        assertThat(info.commands.map { it.file.fileName.toString() }).containsExactly("unsaved.yaml", "unsaved.yaml")
    }

    @Test
    fun `a reference in unsaved text resolves from its path`() {
        val text = """
            appId: com.example
            ---
            - runFlow: other.yaml
        """
        val files = mapOf(
            "sub/other.yaml" to "- tapOn: Beside the text",
            "other.yaml" to "- inputText: at the root",
        )

        val unsaved = { given: FlowFile ->
            FlowFile(given.workspaceRoot.resolve("sub/unsaved.yaml"), given.workspaceRoot, text.trimIndent())
        }

        val info = read(text, files, flowFile = unsaved)

        val subflow = info.commands.getOrNull(0)?.subflow
        assertThat(subflow?.commands?.map { it.name }).containsExactly("tapOn")
        val foundIn = subflow?.commands?.map { "${it.file.parent.fileName}/${it.file.fileName}" }
        assertThat(foundIn).containsExactly("sub/other.yaml")
    }

    @Test
    fun `appId is reported as written`() {
        val flow = """
            appId: ${'$'}{APP}
            ---
            - tapOn: Login
        """

        assertThat(read(flow).appId).isEqualTo("${'$'}{APP}")
    }

    @Test
    fun `properties is empty`() {
        val flow = """
            appId: com.example
            name: Log in
            tags:
              - smoke
            ---
            - tapOn: Login
        """

        val info = read(flow)

        assertThat(info.name).isEqualTo("Log in")
        assertThat(info.properties).isEmpty()
    }

    @Test
    fun `a flow with nothing to mention has no warnings`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: Login
        """

        val info = read(flow)

        assertThat(info.commands.map { it.name }).containsExactly("tapOn")
        assertThat(info.warnings).isEmpty()
    }

    @Test
    fun `readFlow gives the same ids each time`() {
        val flow = """
            appId: com.example
            onFlowStart:
              - tapOn: Start
            ---
            - retry:
                maxRetries: 1
                commands:
                  - tapOn: Submit
            - runFlow: login.yaml
            - runFlow: login.yaml
        """
        val files = mapOf("login.yaml" to "- tapOn: Login")

        val first = everyId(read(flow, files))
        val second = everyId(read(flow, files))

        assertThat(first)
            .containsExactly(
                "/onFlowStart/0",
                "/commands/0",
                "/commands/0/subcommands/0",
                "/commands/1",
                "/commands/1/subflow/commands/0",
                "/commands/2",
                "/commands/2/subflow/commands/0",
            )
            .inOrder()
        assertThat(second).isEqualTo(first)
    }

    @Test
    fun `a subflow reached through a link resolves its references from the link's target`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: linked.yaml
        """
        val files = mapOf(
            "shared/login.yaml" to "- runFlow: helper.yaml",
            "shared/helper.yaml" to "- tapOn: Beside the target",
            "helper.yaml" to "- inputText: beside the link",
        )

        val info = read(flow, files, links = mapOf("linked.yaml" to Path.of("shared/login.yaml")))

        val reached = info.commands.single().subflow?.commands?.single()?.subflow?.commands.orEmpty()
        assertThat(reached.map { it.name }).containsExactly("tapOn")
        assertThat(reached.map { "${it.file.parent.fileName}/${it.file.fileName}" }).containsExactly("shared/helper.yaml")
    }

    @Test
    fun `a flow file that is a link resolves its references from the link's target, and is reported by the path it was given`() {
        val files = mapOf(
            "shared/login.yaml" to "appId: com.example\n---\n- runFlow: helper.yaml",
            "shared/helper.yaml" to "- tapOn: Beside the target",
            "helper.yaml" to "- inputText: beside the link",
            "shared/broken.yaml" to "appId: com.example\n---\n- tapOn: {}",
        )
        val links = mapOf("linked.yaml" to Path.of("shared/login.yaml"), "broken.yaml" to Path.of("shared/broken.yaml"))
        fun given(name: String): (FlowFile) -> FlowFile = { FlowFile(it.workspaceRoot.resolve(name), it.workspaceRoot) }

        val info = read("- tapOn: Not the flow", files, links, flowFile = given("linked.yaml"))
        val problems = load("- tapOn: Not the flow", files, links, flowFile = given("broken.yaml"))

        val reached = info.commands.single().subflow?.commands.orEmpty()
        assertThat(reached.map { it.name }).containsExactly("tapOn")
        assertThat(reached.map { "${it.file.parent.fileName}/${it.file.fileName}" }).containsExactly("shared/helper.yaml")
        assertThat(info.name).isEqualTo("linked")
        assertThat(info.commands.single().file.fileName.toString()).isEqualTo("linked.yaml")
        assertThat(problems.map { it.file.fileName.toString() }).containsExactly("broken.yaml")
    }

    /**
     * The workspace root is itself reached through a link, as every temporary folder on macOS is, so a real path
     * is not under the root the caller gave. The top-level flow is a link and so is the subflow it executes.
     */
    @Test
    fun `a linked flow and a linked subflow are each reported under the workspace root as given`() {
        val files = mapOf(
            "shared/top.yaml" to "appId: com.example\n---\n- runFlow: sub-link.yaml",
            "shared/deep/sub.yaml" to "- tapOn: In the subflow",
            "shared/broken-top.yaml" to "appId: com.example\n---\n- tapOn: {}\n- runFlow: broken-link.yaml",
            "shared/deep/broken-sub.yaml" to "- tapOn: {}",
        )
        val links = mapOf(
            "top-link.yaml" to Path.of("shared/top.yaml"),
            "shared/sub-link.yaml" to Path.of("deep/sub.yaml"),
            "broken-top-link.yaml" to Path.of("shared/broken-top.yaml"),
            "shared/broken-link.yaml" to Path.of("deep/broken-sub.yaml"),
        )

        inWorkspace(files, links) { real ->
            inWorkspace(emptyMap(), links = mapOf("workspace" to real)) { elsewhere ->
                val root = elsewhere.resolve("workspace")
                val underRoot = { file: Path -> root.relativize(file).joinToString("/") }
                val executor = Maestro3FlowExecutor()

                val info = executor.readFlow(FlowFile(root.resolve("top-link.yaml"), root))
                val broken = FlowFile(root.resolve("broken-top-link.yaml"), root)
                val invalid = assertThrows<InvalidFlowException> { executor.readFlow(broken) }

                val runFlow = info.commands.single()
                assertThat(underRoot(runFlow.file)).isEqualTo("top-link.yaml")
                assertThat(runFlow.subflow?.commands?.map { underRoot(it.file) }).containsExactly("shared/deep/sub.yaml")
                assertThat(invalid.diagnostics.map { underRoot(it.file) })
                    .containsExactly("broken-top-link.yaml", "shared/deep/broken-sub.yaml")
            }
        }
    }

    /** The workspace root is reached through a link, so a file's real path is not under the root the caller gave. */
    @Test
    fun `files lists each file under the workspace root as given`() {
        val files = mapOf(
            "flow.yaml" to "appId: com.example\n---\n- runScript: top.js\n- runFlow: flows/sub.yaml",
            "top.js" to "output.top = 1",
            "flows/sub.yaml" to "- runScript: ../scripts/setup.js",
            "scripts/setup.js" to "output.setup = 1",
        )

        inWorkspace(files) { real ->
            inWorkspace(emptyMap(), links = mapOf("workspace" to real)) { elsewhere ->
                val root = elsewhere.resolve("workspace")
                val underRoot = { file: Path -> if (file.startsWith(root)) root.relativize(file).joinToString("/") else "$file" }

                val info = Maestro3FlowExecutor().readFlow(FlowFile(root.resolve("flow.yaml"), root))

                assertThat(info.files.map(underRoot)).containsExactly("top.js", "flows/sub.yaml", "scripts/setup.js")
                assertThat(info.commands.last().subflow?.files?.map(underRoot)).containsExactly("scripts/setup.js")
            }
        }
    }

    @Test
    fun `a subflow's files are its own`() {
        val flow = """
            appId: com.example
            ---
            - runScript: top.js
            - runFlow: sub.yaml
        """
        val files = mapOf(
            "top.js" to "output.top = 1",
            "sub.yaml" to "- runScript: setup.js\n- runFlow: deeper.yaml",
            "setup.js" to "output.setup = 1",
            "deeper.yaml" to "- tapOn: Deeper",
        )

        val info = read(flow, files)

        val subflow = info.commands.last().subflow
        assertThat(info.files.map { it.fileName.toString() }).contains("top.js")
        assertThat(subflow?.files?.map { it.fileName.toString() }).containsExactly("setup.js", "deeper.yaml")
        assertThat(subflow?.commands?.last()?.subflow?.files).isEmpty()
    }

    @Test
    fun `a file named by its extension alone is named by its whole file name`() {
        val text = """
            appId: com.example
            ---
            - tapOn: Login
        """

        val named = { name: String ->
            read(text, flowFile = { FlowFile(it.workspaceRoot.resolve(name), it.workspaceRoot, text.trimIndent()) }).name
        }

        assertThat(named("login.flow.yaml")).isEqualTo("login.flow")
        assertThat(named(".yaml")).isEqualTo(".yaml")
    }

    /** The id of every command of [flow], its subflows' included: each list in the order written, and a command before what is inside it. */
    private fun everyId(flow: FlowInfo): List<String> = (flow.onFlowStart + flow.commands + flow.onFlowComplete).flatMap(::idsFrom)

    private fun idsFrom(command: CommandInfo): List<String> =
        listOf(command.id) + command.subcommands.flatMap(::idsFrom) + command.subflow?.let(::everyId).orEmpty()
}
