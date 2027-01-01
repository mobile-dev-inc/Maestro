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

        assertThat(filter(flows, emptyList(), emptyList())).isEqualTo(flows.keys.toList())
        assertThat(filter(flows, emptyList(), emptyList()).names()).containsExactly("flowB", "flowA", "flowC").inOrder()
    }

    @Test
    fun `003 - Include tags`() {
        val flows =
            flows("flowA" to listOf("included", "someOtherTag"), "flowB" to listOf("notIncluded"), "flowC" to emptyList())

        assertThat(filter(flows, listOf("included"), emptyList()).names()).containsExactly("flowA")
    }

    @Test
    fun `004 - Exclude tags`() {
        val flows = flows("flowA" to listOf("included"), "flowB" to listOf("excluded"), "flowC" to emptyList())

        assertThat(filter(flows, emptyList(), listOf("excluded")).names()).containsExactly("flowA", "flowC").inOrder()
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
        assertThat(filter(flows, listOf("featureB", "featureA"), emptyList()).names())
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
        assertThat(filter(flows, emptyList(), listOf("featureA", "notIncluded")).names()).containsExactly("flowB", "flowC").inOrder()
    }

    @Test
    fun `a flow with an include tag and an exclude tag is dropped`() {
        val flows = flows("both" to listOf("included", "excluded"), "included" to listOf("included"))

        assertThat(filter(flows, listOf("included"), listOf("excluded")).names()).containsExactly("included")
    }

    @Test
    fun `e004 - tags that match no flow are an error that lists the tags`() {
        val flows =
            flows("flowA" to listOf("configInclude", "configExclude"), "flowB" to listOf("parameterInclude", "parameterExclude"))

        val error = assertThrows<FlowSuiteLoadException> {
            filter(flows, listOf("parameterInclude", "configInclude"), listOf("parameterExclude", "configExclude"))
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
            filter(flows("flowA" to emptyList()), listOf("wanted"), emptyList())
        }

        assertThat(error).hasMessageThat().isEqualTo("Include / Exclude tags did not match any Flows:\n\nInclude Tags:\n- wanted\n\nExclude Tags:\n")
    }

    @Test
    fun `a flow listed twice is kept twice when its tags select it, and not at all when they do not`() {
        val flows = flows("smoke" to listOf("smoke"), "slow" to listOf("slow"))
        val (smoke, slow) = flows.keys.toList()
        val listed = listOf(smoke, slow, smoke, slow)

        assertThat(filterByTags(listed, flows, emptyList(), emptyList())).containsExactly(smoke, slow, smoke, slow).inOrder()
        assertThat(filterByTags(listed, flows, listOf("smoke"), emptyList())).containsExactly(smoke, smoke)
        assertThat(filterByTags(listed, flows, emptyList(), listOf("smoke"))).containsExactly(slow, slow)
    }

    /** Filters flows that are each listed once, in the order of the map. */
    private fun filter(flows: Map<FlowFile, FlowInfo>, includeTags: List<String>, excludeTags: List<String>): List<FlowFile> =
        filterByTags(flows.keys.toList(), flows, includeTags, excludeTags)

    private fun flows(vararg flows: Pair<String, List<String>>): Map<FlowFile, FlowInfo> = flows.associate { (name, tags) ->
        FlowFile(path = Path("/workspace/$name.yaml"), workspaceRoot = Path("/workspace")) to flowInfo(name, tags)
    }

    private fun List<FlowFile>.names() = map { it.path.name.removeSuffix(".yaml") }
}
