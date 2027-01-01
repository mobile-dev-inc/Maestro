package maestro.flowrunner

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.id
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

internal class WorkspaceTest {

    @TempDir
    lateinit var folder: Path

    private val root: Path get() = folder.resolve("workspace").createDirectories()

    private val executor = FlowReadingExecutor()

    @Test
    fun `the root is absolute and has no dot segments`() {
        val workspace = Workspace(root.resolve("flows/../."))

        assertThat(workspace.root).isEqualTo(root)
    }

    @Test
    fun `configFile is config yaml at the root`() {
        val config = write("config.yaml", "flows: '**'\n")
        write("subfolder/config.yaml", "flows: '*'\n")

        assertThat(Workspace(root).configFile).isEqualTo(config)
    }

    @Test
    fun `configFile is config yml when there is no config yaml`() {
        val config = write("config.yml", "")

        assertThat(Workspace(root).configFile).isEqualTo(config)
    }

    @Test
    fun `configFile prefers config yaml to config yml`() {
        val yaml = write("config.yaml", "")
        write("config.yml", "")

        assertThat(Workspace(root).configFile).isEqualTo(yaml)
    }

    @Test
    fun `configFile is null when the root has no config file`() {
        write("subfolder/config.yaml", "")
        write("settings.yaml", "flows: '*'\n")

        assertThat(Workspace(root).configFile).isNull()
    }

    @Test
    fun `the config file is not applied unless the client passes it`() {
        write("config.yaml", "includeTags: smoke\n")
        flow("flowA.yaml")

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor)

        assertThat(suite.otherFlows.ids()).containsExactly("flowA.yaml")
    }

    @Test
    fun `by default flows are taken from the whole workspace`() {
        flow("flowA.yaml")
        flow("feature/flowB.yaml")

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(flows = listOf("**")), executor)

        assertThat(suite.otherFlows.ids()).containsExactly("flowA.yaml", "feature/flowB.yaml")
    }

    @Test
    fun `a flow file names the workspace root, and its id is its path relative to the root`() {
        val flow = flow("feature/login/flowA.yaml")

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor, within = listOf(root.resolve("feature/login")))

        assertThat(suite.otherFlows).containsExactly(FlowFile(path = flow, workspaceRoot = root))
        assertThat(suite.otherFlows.ids()).containsExactly("feature/login/flowA.yaml")
    }

    @Test
    fun `a path that does not exist is an error`() {
        flow("flowA.yaml")
        val missing = root.resolve("missing.yaml")

        val error = assertThrows<FlowSuiteLoadException> {
            Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor, within = listOf(root.resolve("flowA.yaml"), missing))
        }

        assertThat(error).hasMessageThat().isEqualTo("Flow path does not exist: ${missing.absolutePathString()}")
        assertThat(executor.read).isEmpty()
    }

    @Test
    fun `a path outside the root is an error`() {
        flow("flowA.yaml")
        val outside = folder.resolve("elsewhere.yaml").apply { writeText(FLOW) }

        val error = assertThrows<FlowSuiteLoadException> {
            Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor, within = listOf(outside))
        }

        assertThat(error).hasMessageThat().isEqualTo("Flow path is outside the workspace: ${outside.absolutePathString()} is not inside $root")
        assertThat(executor.read).isEmpty()
    }

    @Test
    fun `a path that leaves the root through dot segments is outside it`() {
        flow("flowA.yaml")
        folder.resolve("elsewhere.yaml").writeText(FLOW)

        assertThrows<FlowSuiteLoadException> {
            Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor, within = listOf(root.resolve("../elsewhere.yaml")))
        }
    }

    @Test
    fun `one file is the suite, and globs, tags and order are not applied to it`() {
        val flow = flow("feature/flowA.yaml", tags = listOf("slow"))
        flow("flowB.yaml")
        val config = FlowSuiteConfig(
            flows = listOf("nothing/*"),
            includeTags = listOf("smoke"),
            excludeTags = listOf("slow"),
            executionOrder = ExecutionOrder(listOf("flowA")),
        )

        val suite = Workspace(root).loadFlowSuite(config, executor, within = listOf(flow))

        assertThat(suite).isEqualTo(FlowSuite(otherFlows = listOf(FlowFile(flow, root))))
        assertThat(executor.read).containsExactly(flow)
    }

    @Test
    fun `one file is the suite whatever it is called`() {
        val flow = write("notes.txt", FLOW)

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor, within = listOf(flow))

        assertThat(suite.otherFlows.ids()).containsExactly("notes.txt")
    }

    @Test
    fun `one file named twice is still one file`() {
        val flow = flow("flowA.yaml", tags = listOf("slow"))

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(excludeTags = listOf("slow")), executor, within = listOf(flow, flow))

        assertThat(suite.otherFlows.ids()).containsExactly("flowA.yaml")
    }

    @Test
    fun `one file that does not load fails the load`() {
        val broken = write("broken.yaml", "appId: com.example.app\n")

        val error = assertThrows<InvalidFlowsException> {
            Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor, within = listOf(broken))
        }

        assertThat(error.diagnosticsByFlow.keys).containsExactly(FlowFile(broken, root))
    }

    @Test
    fun `files are taken whatever the globs say`() {
        val flowA = flow("feature/deep/flowA.yaml")
        val flowB = flow("other/flowB.yaml")

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(flows = listOf("nothing/*")), executor, within = listOf(flowA, flowB))

        assertThat(suite.otherFlows.ids()).containsExactly("feature/deep/flowA.yaml", "other/flowB.yaml").inOrder()
    }

    @Test
    fun `tags and order are applied to several files`() {
        val flowA = flow("flowA.yaml", tags = listOf("smoke"))
        val flowB = flow("flowB.yaml", tags = listOf("smoke"))
        val flowC = flow("flowC.yaml", tags = listOf("slow"))
        val config =
            FlowSuiteConfig(includeTags = listOf("smoke"), executionOrder = ExecutionOrder(listOf("flowB"), continueOnFailure = false))

        val suite = Workspace(root).loadFlowSuite(config, executor, within = listOf(flowA, flowB, flowC))

        assertThat(suite).isEqualTo(
            FlowSuite(
                orderedFlows = listOf(FlowFile(flowB, root)),
                orderedFlowsContinueOnFailure = false,
                otherFlows = listOf(FlowFile(flowA, root)),
            ),
        )
    }

    @Test
    fun `a file among several that is not a flow file is left out`() {
        val flowA = flow("flowA.yaml")
        val flowB = flow("flowB.yaml")
        val notes = write("notes.txt", FLOW)
        val settings = write("settings.yaml", "platform:\n  ios:\n    disableAnimations: true\n")

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor, within = listOf(flowA, notes, settings, flowB))

        assertThat(suite.otherFlows.ids()).containsExactly("flowA.yaml", "flowB.yaml").inOrder()
    }

    @Test
    fun `files come before the flows found in directories`() {
        val named = flow("zzz/named.yaml")
        flow("aaa/found.yaml")

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor, within = listOf(root.resolve("aaa"), named))

        assertThat(suite.otherFlows.ids()).containsExactly("zzz/named.yaml", "aaa/found.yaml").inOrder()
    }

    @Test
    fun `a flow named as a file and found in a directory is in the suite twice, and is read once`() {
        val flow = flow("flowA.yaml")
        flow("flowB.yaml")

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor, within = listOf(flow, root))

        assertThat(suite.otherFlows.ids()).containsExactly("flowA.yaml", "flowA.yaml", "flowB.yaml")
        assertThat(suite.otherFlows.ids().first()).isEqualTo("flowA.yaml")
        assertThat(executor.read.count { it == flow }).isEqualTo(1)
    }

    @Test
    fun `a flow inside two directories, one of which holds the other, is in the suite twice`() {
        flow("top.yaml")
        val nested = flow("feature/nested.yaml")
        flow("feature/deep/unmatched.yaml")

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor, within = listOf(root, root.resolve("feature")))

        // `*` relative to the root takes top.yaml, and relative to feature takes nested.yaml, which both searches find.
        assertThat(suite.otherFlows.ids()).containsExactly("top.yaml", "feature/nested.yaml", "feature/nested.yaml")
        assertThat(executor.read.count { it == nested }).isEqualTo(1)
    }

    @Test
    fun `a flow found twice that the execution order names is ordered once and is not among the other flows`() {
        val flowA = flow("flowA.yaml")
        flow("flowB.yaml")
        val config = FlowSuiteConfig(executionOrder = ExecutionOrder(listOf("flowA")))

        val suite = Workspace(root).loadFlowSuite(config, executor, within = listOf(flowA, root))

        assertThat(suite.orderedFlows.ids()).containsExactly("flowA.yaml")
        assertThat(suite.otherFlows.ids()).containsExactly("flowB.yaml")
    }

    @Test
    fun `a flow found twice that tags do not select is not in the suite`() {
        val slow = flow("slow.yaml", tags = listOf("slow"))
        flow("smoke.yaml", tags = listOf("smoke"))

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(excludeTags = listOf("slow")), executor, within = listOf(slow, root))

        assertThat(suite.otherFlows.ids()).containsExactly("smoke.yaml")
    }

    @Test
    fun `the file the config was read from is not a flow, whatever it is called and whatever it holds`() {
        flow("flowA.yaml")
        val configFile = write("suite.yaml", "")

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig.fromFile(configFile), executor)

        assertThat(suite.otherFlows.ids()).containsExactly("flowA.yaml")
        assertThat(executor.read).doesNotContain(configFile)
    }

    @Test
    fun `the same file is a flow candidate when the config does not say it was read from it`() {
        flow("flowA.yaml")
        val configFile = write("suite.yaml", "")
        val config = FlowSuiteConfig.fromFile(configFile).copy(file = null)

        val error = assertThrows<InvalidFlowsException> { Workspace(root).loadFlowSuite(config, executor) }

        assertThat(error.diagnosticsByFlow.keys).containsExactly(FlowFile(configFile, root))
    }

    @Test
    fun `the file the config was read from is left out when it is named among several files`() {
        val flowA = flow("flowA.yaml")
        val flowB = flow("flowB.yaml")
        val configFile = write("suite.yaml", "")

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig.fromFile(configFile), executor, within = listOf(flowA, configFile, flowB))

        assertThat(suite.otherFlows.ids()).containsExactly("flowA.yaml", "flowB.yaml").inOrder()
    }

    @Test
    fun `the globs are matched relative to each directory flows are taken from`() {
        flow("android/smoke/flowA.yaml")
        flow("android/flowB.yaml")
        flow("ios/smoke/flowC.yaml")
        flow("ios/other/flowD.yaml")
        flow("smoke/flowE.yaml")

        val suite = Workspace(root).loadFlowSuite(
            FlowSuiteConfig(flows = listOf("smoke/*")),
            executor,
            within = listOf(root.resolve("android"), root.resolve("ios")),
        )

        assertThat(suite.otherFlows.ids()).containsExactly("android/smoke/flowA.yaml", "ios/smoke/flowC.yaml")
    }

    @Test
    fun `the default glob takes the top folder of each directory only`() {
        flow("android/flowA.yaml")
        flow("android/deep/flowB.yaml")

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor, within = listOf(root.resolve("android")))

        assertThat(suite.otherFlows.ids()).containsExactly("android/flowA.yaml")
    }

    @Test
    fun `a flow the globs leave out is never read`() {
        flow("flowA.yaml")
        val broken = write("drafts/broken.yaml", "not a flow\n")

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(flows = listOf("**", "!drafts/**")), executor)

        assertThat(suite.otherFlows.ids()).containsExactly("flowA.yaml")
        assertThat(executor.read).doesNotContain(broken)
    }

    @Test
    fun `a flow that tags would not select is read all the same, so one that does not load fails the load`() {
        flow("flowA.yaml", tags = listOf("smoke"))
        val broken = write("broken.yaml", "tags:\n  - slow\n")

        val error = assertThrows<InvalidFlowsException> {
            Workspace(root).loadFlowSuite(FlowSuiteConfig(includeTags = listOf("smoke")), executor)
        }

        assertThat(error.diagnosticsByFlow.keys).containsExactly(FlowFile(broken, root))
    }

    @Test
    fun `every flow that does not load is in the one exception`() {
        flow("flowA.yaml")
        val first = write("brokenA.yaml", "appId: com.example.app\n- launchApp\n")
        val second = write("brokenB.yaml", "- launchApp\n")

        val error = assertThrows<InvalidFlowsException> { Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor) }

        assertThat(error.diagnosticsByFlow.keys).containsExactly(FlowFile(first, root), FlowFile(second, root))
        assertThat(error.diagnostics.map { it.file }).containsExactly(first, second)
        assertThat(error).hasMessageThat().startsWith("2 flows do not load:\n")
        assertThat(error).hasMessageThat().contains("brokenA.yaml:\n  $first:1: The flow has no --- line")
        assertThat(error).hasMessageThat().contains("brokenB.yaml:\n  $second:1: The flow has no --- line")
        // Every candidate was tried, the ones that load included.
        assertThat(executor.read).containsExactly(root.resolve("flowA.yaml"), first, second)
    }

    @Test
    fun `a file shaped like a workspace config is not a flow, and neither is one named config`() {
        flow("flowA.yaml")
        write("settings.yaml", "includeTags:\n  - smoke\nplatform:\n  android:\n    disableAnimations: true\n")
        write("feature/config.yaml", "anything: at all\n")
        write("feature/config.yml", "anything: at all\n")
        write("notes.txt", FLOW)

        val suite = Workspace(root).loadFlowSuite(FlowSuiteConfig(flows = listOf("**")), executor)

        assertThat(suite.otherFlows.ids()).containsExactly("flowA.yaml")
    }

    @Test
    fun `a file with a key no workspace config has is a flow candidate`() {
        val candidate = write("candidate.yaml", "includeTags:\n  - smoke\nappId: com.example.app\n")

        val error = assertThrows<InvalidFlowsException> { Workspace(root).loadFlowSuite(FlowSuiteConfig(), executor) }

        assertThat(error.diagnosticsByFlow.keys).containsExactly(FlowFile(candidate, root))
    }

    private fun flow(relativePath: String, tags: List<String> = emptyList()): Path {
        val tagLines = if (tags.isEmpty()) "" else "tags:\n" + tags.joinToString("") { "  - $it\n" }
        return write(relativePath, "appId: com.example.app\n$tagLines---\n- launchApp\n")
    }

    private fun write(relativePath: String, text: String): Path =
        root.resolve(relativePath).apply {
            parent.createDirectories()
            writeText(text)
        }

    private fun List<FlowFile>.ids() = map { it.id }

    private companion object {
        const val FLOW = "appId: com.example.app\n---\n- launchApp\n"
    }
}
