package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.maestro2.Maestro2FlowExecutor
import maestro.flowrunner.FlowSuite
import maestro.flowrunner.FlowSuiteConfig
import maestro.flowrunner.Workspace
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.BeforeEach
import java.nio.file.Path

class TestCommandTest {

    private lateinit var testCommand: TestCommand

    @BeforeEach
    fun setUp() {
        testCommand = TestCommand()
    }

    /*****************************************
    *** includesWebFlow Tests ***
    ******************************************/
    @Test
    fun `includesWebFlow should return false when the suite has no flows`() {
        val suite = FlowSuite()
        val result = testCommand.includesWebFlow(suite)
        assertThat(result).isFalse()
    }

    @Test
    fun `includesWebFlow should return true when the suite contains both mobile & web flow`() {
        val workspacePath = getTestResourcePath("workspaces/test_command_test/00_mixed_web_mobile_flow_tests")
        val suite = suiteOf(workspacePath)
        val includesWebFlow = testCommand.includesWebFlow(suite)
        assertThat(includesWebFlow).isTrue()
    }

    @Test
    fun `includesWebFlow should return true when the suite contains web flows only`() {
        val workspacePath = getTestResourcePath("workspaces/test_command_test/01_web_only")
        val suite = suiteOf(workspacePath)
        val result = testCommand.includesWebFlow(suite)
        assertThat(result).isTrue()
    }

    @Test
    fun `includesWebFlow should return false when no web flows exist`() {
        val workspacePath = getTestResourcePath("workspaces/test_command_test/02_mobile_only")
        val suite = suiteOf(workspacePath)
        val result = testCommand.includesWebFlow(suite)
        assertThat(result).isFalse()
    }

    @Test
    fun `includesWebFlow should return true if after config mixed flows exist`() {
        val workspacePath = getTestResourcePath("workspaces/test_command_test/03_mixed_with_config_execution_order")
        val suite = suiteOf(workspacePath)
        val result = testCommand.includesWebFlow(suite)
        assertThat(result).isTrue()
    }

    @Test
    fun `includesWebFlow should return false if after config no web flows exist`() {
        val workspacePath = getTestResourcePath("workspaces/test_command_test/04_web_only_with_config_execution_order")
        val suite = suiteOf(workspacePath)
        val result = testCommand.includesWebFlow(suite)
        assertThat(result).isFalse()
    }

    /*****************************************
    ******** allFlowsAreWebFlow Tests ********
    ******************************************/
    @Test
    fun `allFlowsAreWebFlow should return false when the suite has no flows`() {
        val suite = FlowSuite()
        val result = testCommand.allFlowsAreWebFlow(suite)
        assertThat(result).isFalse()
    }

    @Test
    fun `allFlowsAreWebFlow should return false when the suite contains both mobile & web flow`() {
        val workspacePath = getTestResourcePath("workspaces/test_command_test/00_mixed_web_mobile_flow_tests")
        val suite = suiteOf(workspacePath)
       val result = testCommand.allFlowsAreWebFlow(suite)
       assertThat(result).isFalse()
    }

    @Test
    fun `allFlowsAreWebFlow should return true when the suite contains web flows only`() {
        val workspacePath = getTestResourcePath("workspaces/test_command_test/01_web_only")
        val suite = suiteOf(workspacePath)
        val result = testCommand.allFlowsAreWebFlow(suite)
        assertThat(result).isTrue()
    }

    @Test
    fun `allFlowsAreWebFlow should return false when no web flows exist`() {
        val workspacePath = getTestResourcePath("workspaces/test_command_test/02_mobile_only")
        val suite = suiteOf(workspacePath)
        val result = testCommand.allFlowsAreWebFlow(suite)
        assertThat(result).isFalse()
    }

    @Test
    fun `allFlowsAreWebFlow should return false if after config mixed flows exist`() {
        val workspacePath = getTestResourcePath("workspaces/test_command_test/03_mixed_with_config_execution_order")
        val suite = suiteOf(workspacePath)
        val result = testCommand.allFlowsAreWebFlow(suite)
        assertThat(result).isFalse()
    }

    @Test
    fun `allFlowsAreWebFlow should return false if after config no web flows exist`() {
        val workspacePath = getTestResourcePath("workspaces/test_command_test/04_web_only_with_config_execution_order")
        val suite = suiteOf(workspacePath)
        val result = testCommand.includesWebFlow(suite)
        assertThat(result).isFalse()
    }

    /*****************************************
    ************ Common Functions ************
    ******************************************/
    /** The suite `maestro test <workspacePath>` runs: the folder's flows, chosen by its config when it has one. */
    private fun suiteOf(workspacePath: Path): FlowSuite {
        val workspace = Workspace(workspacePath)
        val config = workspace.configFile?.let { FlowSuiteConfig.fromFile(it) } ?: FlowSuiteConfig()
        return workspace.loadFlowSuite(config, Maestro2FlowExecutor())
    }

    private fun getTestResourcePath(resourcePath: String): Path {
        val resourceUrl = javaClass.classLoader.getResource(resourcePath)
        requireNotNull(resourceUrl) { "Test resource not found: $resourcePath" }
        return Path.of(resourceUrl.toURI())
    }
}
