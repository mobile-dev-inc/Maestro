package maestro.flowrunner

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.io.path.Path
import kotlin.io.path.name

/** The tag cases of `WorkspaceExecutionPlannerTest`, against [filterByTags] directly, with maps built by hand. */
internal class FilterByTagsTest {

    @Test
    fun `with no tags every flow is kept, in the order of the map`() {
        val flows = flows("flowB" to listOf("b"), "flowA" to emptyList(), "flowC" to listOf("c"))

        assertThat(filterByTags(flows, emptyList(), emptyList())).isEqualTo(flows)
        assertThat(filterByTags(flows, emptyList(), emptyList()).names()).containsExactly("flowB", "flowA", "flowC").inOrder()
    }

    @Test
    fun `003 - Include tags`() {
        val flows =
            flows("flowA" to listOf("included", "someOtherTag"), "flowB" to listOf("notIncluded"), "flowC" to emptyList())

        assertThat(filterByTags(flows, listOf("included"), emptyList()).names()).containsExactly("flowA")
    }

    @Test
    fun `004 - Exclude tags`() {
        val flows = flows("flowA" to listOf("included"), "flowB" to listOf("excluded"), "flowC" to emptyList())

        assertThat(filterByTags(flows, emptyList(), listOf("excluded")).names()).containsExactly("flowA", "flowC").inOrder()
    }

    @Test
    fun `010 - Global include tags`() {
        val flows = flows(
            "flowA" to listOf("included", "featureA"),
            "flowA_subflow" to listOf("featureA"),
            "flowB" to listOf("featureB"),
            "flowC" to listOf("featureC"),
            "flowD" to emptyList(),
        )

        // A flow needs one of the include tags, not all of them.
        assertThat(filterByTags(flows, listOf("featureB", "featureA"), emptyList()).names())
            .containsExactly("flowA", "flowA_subflow", "flowB").inOrder()
    }

    @Test
    fun `011 - Global exclude tags`() {
        val flows = flows(
            "flowA" to listOf("featureA"),
            "flowB" to listOf("featureB"),
            "flowC" to emptyList(),
            "flowD" to listOf("notIncluded", "featureB"),
        )

        // One exclude tag is enough to drop a flow.
        assertThat(filterByTags(flows, emptyList(), listOf("featureA", "notIncluded")).names()).containsExactly("flowB", "flowC").inOrder()
    }

    @Test
    fun `a flow with an include tag and an exclude tag is dropped`() {
        val flows = flows("both" to listOf("included", "excluded"), "included" to listOf("included"))

        assertThat(filterByTags(flows, listOf("included"), listOf("excluded")).names()).containsExactly("included")
    }

    @Test
    fun `e004 - tags that match no flow are an error that lists the tags`() {
        val flows =
            flows("flowA" to listOf("configInclude", "configExclude"), "flowB" to listOf("parameterInclude", "parameterExclude"))

        val error = assertThrows<FlowSuiteLoadException> {
            filterByTags(flows, listOf("parameterInclude", "configInclude"), listOf("parameterExclude", "configExclude"))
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
    fun `the error lists nothing under a kind of tag that was not given`() {
        val error = assertThrows<FlowSuiteLoadException> {
            filterByTags(flows("flowA" to emptyList()), listOf("wanted"), emptyList())
        }

        assertThat(error).hasMessageThat().isEqualTo("Include / Exclude tags did not match any Flows:\n\nInclude Tags:\n- wanted\n\nExclude Tags:\n")
    }

    private fun flows(vararg flows: Pair<String, List<String>>): Map<FlowFile, FlowInfo> = flows.associate { (name, tags) ->
        FlowFile(path = Path("/workspace/$name.yaml"), workspaceRoot = Path("/workspace")) to flowInfo(name, tags)
    }

    private fun Map<FlowFile, FlowInfo>.names() = keys.map { it.path.name.removeSuffix(".yaml") }
}
