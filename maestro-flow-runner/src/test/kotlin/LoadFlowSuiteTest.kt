package maestro.flowrunner

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.FlowFile
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.absolutePathString
import kotlin.io.path.isDirectory

/**
 * The cases of `WorkspaceExecutionPlannerTest`, against [Workspace.loadFlowSuite], with the same fixtures
 * and the same expected flows. Each test keeps the name it has there. The cases that start with `e` are the
 * planner's error fixtures for the errors selection itself raises, with the messages it gives for them.
 *
 * The planner finds the config file and merges the caller's tags itself. Here the client does both before
 * it calls, so [loadSuite] does what a client does.
 */
internal class LoadFlowSuiteTest {

    private val executor = FlowReadingExecutor()

    @Test
    fun `000 - Individual file`() {
        val suite = loadSuite("/workspaces/000_individual_file/flow.yaml")

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/000_individual_file/flow.yaml"),
        )
    }

    @Test
    fun `001 - Simple workspace`() {
        val suite = loadSuite("/workspaces/001_simple")

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/001_simple/flowA.yaml"),
            path("/workspaces/001_simple/flowB.yaml"),
        )
    }

    @Test
    fun `001 - Multiple files`() {
        val suite = loadSuite(
            "/workspaces/001_simple/flowA.yaml",
            "/workspaces/001_simple/flowB.yaml",
        )

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/001_simple/flowA.yaml"),
            path("/workspaces/001_simple/flowB.yaml"),
        )
    }

    @Test
    fun `002 - Workspace with subflows`() {
        val suite = loadSuite("/workspaces/002_subflows")

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/002_subflows/flowA.yaml"),
            path("/workspaces/002_subflows/flowB.yaml"),
        )
    }

    @Test
    fun `002 - Multiple folders`() {
        val suite = loadSuite(
            "/workspaces/001_simple",
            "/workspaces/002_subflows",
        )

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/001_simple/flowA.yaml"),
            path("/workspaces/001_simple/flowB.yaml"),
            path("/workspaces/002_subflows/flowA.yaml"),
            path("/workspaces/002_subflows/flowB.yaml"),
        )
    }

    @Test
    fun `002 - Multiple files and folders`() {
        val suite = loadSuite(
            "/workspaces/000_individual_file/flow.yaml",
            "/workspaces/001_simple",
            "/workspaces/002_subflows",
            "/workspaces/003_include_tags/flowC.yaml",
        )

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/000_individual_file/flow.yaml"),
            path("/workspaces/001_simple/flowA.yaml"),
            path("/workspaces/001_simple/flowB.yaml"),
            path("/workspaces/002_subflows/flowA.yaml"),
            path("/workspaces/002_subflows/flowB.yaml"),
            path("/workspaces/003_include_tags/flowC.yaml"),
        )
    }

    @Test
    fun `003 - Include tags`() {
        val suite = loadSuite("/workspaces/003_include_tags", includeTags = listOf("included"))

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/003_include_tags/flowA.yaml"),
        )
    }

    @Test
    fun `004 - Exclude tags`() {
        val suite = loadSuite("/workspaces/004_exclude_tags", excludeTags = listOf("excluded"))

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/004_exclude_tags/flowA.yaml"),
            path("/workspaces/004_exclude_tags/flowC.yaml"),
        )
    }

    @Test
    fun `005 - Custom include pattern`() {
        val suite = loadSuite("/workspaces/005_custom_include_pattern")

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/005_custom_include_pattern/featureA/flowA.yaml"),
            path("/workspaces/005_custom_include_pattern/featureB/flowB.yaml"),
        )
    }

    @Test
    fun `006 - Include subfolders`() {
        val suite = loadSuite("/workspaces/006_include_subfolders")

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/006_include_subfolders/featureA/flowA.yaml"),
            path("/workspaces/006_include_subfolders/featureB/flowB.yaml"),
            path("/workspaces/006_include_subfolders/featureC/subfolder/flowC.yaml"),
            path("/workspaces/006_include_subfolders/flowD.yaml"),
        )
    }

    @Test
    fun `007 - Empty config`() {
        val suite = loadSuite("/workspaces/007_empty_config")

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/007_empty_config/flowA.yaml"),
            path("/workspaces/007_empty_config/flowB.yaml"),
        )
    }

    @Test
    fun `008 - Literal pattern`() {
        val suite = loadSuite("/workspaces/008_literal_pattern")

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/008_literal_pattern/featureA/flowA.yaml"),
        )
    }

    @Test
    fun `009 - Custom fields in config`() {
        val suite = loadSuite("/workspaces/009_custom_config_fields")

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/009_custom_config_fields/flowA.yaml"),
            path("/workspaces/009_custom_config_fields/flowB.yaml"),
        )
    }

    @Test
    fun `010 - Global include tags`() {
        val suite = loadSuite("/workspaces/010_global_include_tags", includeTags = listOf("featureB"))

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/010_global_include_tags/flowA.yaml"),
            path("/workspaces/010_global_include_tags/flowA_subflow.yaml"),
            path("/workspaces/010_global_include_tags/flowB.yaml"),
        )
    }

    @Test
    fun `011 - Global exclude tags`() {
        val suite = loadSuite("/workspaces/011_global_exclude_tags", excludeTags = listOf("featureA"))

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/011_global_exclude_tags/flowB.yaml"),
            path("/workspaces/011_global_exclude_tags/flowC.yaml"),
            path("/workspaces/011_global_exclude_tags/flowE.yaml"),
        )
    }

    @Test
    fun `013 - Execution order is respected`() {
        val suite = loadSuite("/workspaces/013_execution_order")

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/013_execution_order/flowA.yaml"),
        )
        assertThat(suite.orderedFlows.paths()).containsExactly(
            path("/workspaces/013_execution_order/flowB.yaml"),
            path("/workspaces/013_execution_order/flowCWithCustomName.yaml"),
            path("/workspaces/013_execution_order/flowD.yaml"),
        ).inOrder()
    }

    @Test
    fun `014 - Config not null`() {
        val suite = loadSuite(
            "/workspaces/014_config_not_null",
            configFile = "/workspaces/014_config_not_null/config/another_config.yaml",
        )

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/014_config_not_null/flowA.yaml"),
        )
    }

    /**
     * The planner's test reads the notification settings and `disableRetries` off the config it returns. The
     * runner ignores those keys, so what is left of the case is the execution order, and that a file holding
     * them still gives a suite.
     */
    @Test
    fun `017 - Upload configs on local and cloud both are supported`() {
        val config = FlowSuiteConfig.fromFile(path("/workspaces/015_workspace_cloud_configs/config.yaml"))
        val suite = loadSuite(
            "/workspaces/015_workspace_cloud_configs",
            includeTags = listOf("included"),
            excludeTags = listOf("notIncluded"),
        )

        assertThat(config.executionOrder?.flowsOrder).containsExactly("flowA", "flowB").inOrder()
        assertThat(suite.orderedFlows.paths()).containsExactly(
            path("/workspaces/015_workspace_cloud_configs/flowA.yaml"),
            path("/workspaces/015_workspace_cloud_configs/flowB.yaml"),
        ).inOrder()
        assertThat(suite.otherFlows).isEmpty()
    }

    /**
     * The planner's test reads the platform settings off the config it returns. The runner does not read
     * `platform`, so what is left of the case is that the key is ignored: the config holds what the file
     * says about selection and nothing else.
     */
    @Test
    fun `017 - Upload platform configs on are supported`() {
        val file = path("/workspaces/015_workspace_cloud_configs/config.yaml")
        val config = FlowSuiteConfig.fromFile(file)

        assertThat(config).isEqualTo(
            FlowSuiteConfig(
                includeTags = listOf("included"),
                excludeTags = listOf("notIncluded"),
                executionOrder = ExecutionOrder(flowsOrder = listOf("flowA", "flowB")),
                file = file,
            ),
        )
    }

    @Test
    fun `018 - Additional config files in workspace are not treated as flows`() {
        val suite = loadSuite("/workspaces/018_additional_config_files")

        // regression_config.yaml and platform_settings.yaml are shaped like configs, so they are not flows.
        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/018_additional_config_files/flowA.yaml"),
            path("/workspaces/018_additional_config_files/flowB.yaml"),
        )
    }

    @Test
    fun `019 - Negation pattern excludes a single file`() {
        val suite = loadSuite("/workspaces/019_negation_exclude_single_file")

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/019_negation_exclude_single_file/flowA.yaml"),
            path("/workspaces/019_negation_exclude_single_file/flowB.yaml"),
        )
    }

    @Test
    fun `020 - Negation pattern excludes a subdirectory`() {
        val suite = loadSuite("/workspaces/020_negation_exclude_directory")

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/020_negation_exclude_directory/featureA/flowA.yaml"),
            path("/workspaces/020_negation_exclude_directory/featureB/flowB.yaml"),
        )
    }

    @Test
    fun `021 - Negation combined with specific positive patterns`() {
        val suite = loadSuite("/workspaces/021_negation_with_specific_positive")

        assertThat(suite.otherFlows.paths()).containsExactly(
            path("/workspaces/021_negation_with_specific_positive/featureA/flowA.yaml"),
            path("/workspaces/021_negation_with_specific_positive/featureB/flowB.yaml"),
        )
    }

    @Test
    fun `e000 - flow path does not exist`() {
        val missing = path("/workspaces").resolve("e000_flow_path_does_not_exist/workspace")

        val error = assertThrows<FlowSuiteLoadException> {
            Workspace(path("/workspaces")).loadFlowSuite(FlowSuiteConfig(), executor, within = listOf(missing))
        }

        assertThat(error).hasMessageThat().isEqualTo("Flow path does not exist: ${missing.absolutePathString()}")
    }

    @Test
    fun `e001 - directory does not contain flow files`() {
        val workspace = "/workspaces/e001_directory_does_not_contain_flow_files/workspace"

        val error = assertThrows<FlowSuiteLoadException> { loadSuite(workspace) }

        assertThat(error).hasMessageThat().isEqualTo(
            "Flow directories do not contain any Flow files: ${path(workspace).absolutePathString()}",
        )
    }

    @Test
    fun `e002 - top level directory does not contain flow files`() {
        val workspace = "/workspaces/e002_top_level_directory_does_not_contain_flow_files/workspace"

        val error = assertThrows<FlowSuiteLoadException> { loadSuite(workspace) }

        assertThat(error).hasMessageThat().isEqualTo(
            """
            Top-level directories do not contain any Flows: ${path(workspace).absolutePathString()}
            To configure Maestro to run Flows in subdirectories, check out the following resources:
              * https://maestro.mobile.dev/cli/test-suites-and-reports#inclusion-patterns
              * https://blog.mobile.dev/maestro-best-practices-structuring-your-test-suite-54ec390c5c82
            """.trimIndent(),
        )
    }

    @Test
    fun `e003 - flow inclusion pattern does not match any flow files`() {
        val error = assertThrows<FlowSuiteLoadException> {
            loadSuite("/workspaces/e003_flow_inclusion_pattern_does_not_match_any_flow_files/workspace")
        }

        assertThat(error).hasMessageThat().isEqualTo(
            """
            Flow inclusion pattern(s) did not match any Flow files:
            - FlowA.yaml
            - FlowB.yaml
            """.trimIndent(),
        )
    }

    @Test
    fun `e004 - tags config does not match any flow files`() {
        val error = assertThrows<FlowSuiteLoadException> {
            loadSuite(
                "/workspaces/e004_tags_config_does_not_match_any_flow_files/workspace",
                includeTags = listOf("parameterInclude"),
                excludeTags = listOf("parameterExclude"),
            )
        }

        assertThat(error).hasMessageThat().isEqualTo(
            """
            Include / Exclude tags did not match any Flows:

            Include Tags:
            - parameterInclude
            - configInclude

            Exclude Tags:
            - parameterExclude
            - configExclude
            """.trimIndent(),
        )
    }

    @Test
    fun `e024 - only negation patterns`() {
        val error =
            assertThrows<FlowSuiteLoadException> { loadSuite("/workspaces/e024_only_negation_patterns/workspace") }

        assertThat(error).hasMessageThat().isEqualTo(
            """
            Flow inclusion patterns contain only negation patterns, so no Flows would match:
            - !ignored.yaml

            Add a positive pattern to select the Flows to run. For example, to run all Flows except the negated ones:

            flows:
              - "*"
              - "!ignored.yaml"
            """.trimIndent(),
        )
    }

    /**
     * Loads a suite the way a client does. The config is [configFile] when given, or else the config file of
     * the first directory in [within] that has one, or else the defaults. The caller's tags go in front of
     * the config's. A single file gets no config, as the planner gives it none.
     */
    private fun loadSuite(
        vararg within: String,
        includeTags: List<String> = emptyList(),
        excludeTags: List<String> = emptyList(),
        configFile: String? = null,
    ): FlowSuite {
        val paths = within.map(::path)
        val configPath = configFile?.let(::path)
            ?: paths.filter { it.isDirectory() }.firstNotNullOfOrNull { Workspace(it).configFile }
        val fromFile = configPath?.let(FlowSuiteConfig::fromFile) ?: FlowSuiteConfig()
        val config = fromFile.copy(
            includeTags = includeTags + fromFile.includeTags,
            excludeTags = excludeTags + fromFile.excludeTags,
        )
        return Workspace(path("/workspaces")).loadFlowSuite(config, executor, within = paths)
    }

    private fun List<FlowFile>.paths(): List<Path> = map { it.path }

    private fun path(resource: String): Path =
        Paths.get(checkNotNull(LoadFlowSuiteTest::class.java.getResource(resource)) { "No test resource $resource" }.toURI())
}
