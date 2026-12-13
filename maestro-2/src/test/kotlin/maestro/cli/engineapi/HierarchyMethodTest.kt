package maestro.cli.engineapi

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import maestro.TreeNode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** `hierarchy`: the forms this engine has for the text of a screen. */
class HierarchyMethodTest {

    private val screen = TreeNode(
        children = listOf(
            TreeNode(
                attributes = mutableMapOf("text" to "Say \"hi\"", "hintText" to "", "bounds" to "[0,0][100,40]", "ignoreBoundsFiltering" to "false"),
                clickable = true,
                enabled = true,
                children = listOf(TreeNode(attributes = mutableMapOf("resource-id" to "label"), selected = true)),
            ),
            TreeNode(attributes = mutableMapOf("text" to "Later"), checked = false),
        ),
    )

    @Test
    fun `as csv, each element is a line that names its parent`() {
        assertThat(HierarchyMethod.csv(screen)).isEqualTo(
            """
            element_num,depth,attributes,parent_num
            0,0,"",
            1,1,"text=Say ""hi""; bounds=[0,0][100,40]; clickable=true; enabled=true",0
            2,2,"resource-id=label; selected=true",1
            3,1,"text=Later",0

            """.trimIndent()
        )
        assertThat(HierarchyMethod.csv(null)).isEqualTo("element_num,depth,attributes,parent_num\n")
    }

    @Test
    fun `as a tree, it is the whole of what the device said, less what it left unsaid`() {
        val tree = HierarchyMethod.tree(TreeNode(attributes = mutableMapOf("text" to "Later", "hintText" to ""), checked = false))

        assertThat(tree.lines().map { it.trim() }).containsExactly(
            "{", "\"attributes\" : {", "\"text\" : \"Later\",", "\"hintText\" : \"\"", "},", "\"children\" : [ ],", "\"checked\" : false", "}",
        ).inOrder()
        assertThat(tree).doesNotContain("clickable")
    }

    @Test
    fun `a format it has not is turned down before a device is connected to`() {
        val sessions = DeviceSessions(connect = { _, _ -> error("not to be connected to") })

        val refused = assertThrows<EngineApiError> {
            HierarchyMethod.hierarchy(sessions, "a-device", buildJsonObject { put("format", "yaml") })
        }

        assertThat(refused.message).isEqualTo("No such format for a hierarchy: yaml")
    }
}
