package maestro.cli.engineapi

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/** `plan`: which flows a selection holds, and what it takes to run them somewhere else. */
class PlanMethodTest {

    @TempDir
    lateinit var dir: Path

    private fun plan(vararg flows: File, more: JsonObjectBuilder.() -> Unit = {}): JsonObject =
        PlanMethod.plan(buildJsonObject {
            putJsonArray("flows") { flows.forEach { add(it.path) } }
            more()
        })

    private fun refused(vararg flows: File, more: JsonObjectBuilder.() -> Unit = {}): String =
        assertThrows<EngineApiError> { plan(*flows, more = more) }.message!!

    private fun resourceFile(path: String): File = File(javaClass.getResource(path)!!.toURI())

    private fun androidFlow(): File = resourceFile("/workspaces/cloud_test/android/flow.yaml")
    private fun webFlow(): File = resourceFile("/workspaces/cloud_test/web/flow.yaml")
    private fun taggedFlows(): File = resourceFile("/workspaces/cloud_test/tagged")

    private fun file(name: String, text: String): File =
        dir.resolve(name).also { Files.createDirectories(it.parent) }.toFile().also { it.writeText(text) }

    private fun JsonObject.groups(): List<JsonObject> = getValue("groups").jsonArray.map { it.jsonObject }

    private fun JsonObject.flowNames(): List<String> =
        getValue("flows").jsonArray.map { File(it.jsonObject.getValue("path").jsonPrimitive.content).name }

    private fun JsonObject.workspace(): JsonObject = getValue("workspace").jsonObject

    private fun JsonObject.fileNames(): List<String> {
        val root = Path.of(getValue("root").jsonPrimitive.content)
        return getValue("files").jsonArray.map { root.relativize(Path.of(it.jsonPrimitive.content)).toString() }
    }

    // ---- which flows, in what order ----

    @Test
    fun `a flow file is one group of one flow`() {
        val group = plan(androidFlow()).groups().single()

        assertThat(group.flowNames()).containsExactly("flow.yaml")
        assertThat(group.getValue("ordered").jsonPrimitive.boolean).isFalse()
        assertThat(group.getValue("stop_on_failure").jsonPrimitive.boolean).isFalse()
        assertThat(group.getValue("flows").jsonArray.single().jsonObject).doesNotContainKey("url")
    }

    @Test
    fun `a flow goes by its name, or by its file's, and says what it declares`() {
        val named = file(
            "flows/login.yaml",
            "appId: com.example.app\nname: Log in\ntags:\n  - smoke\nproperties:\n  owner: accounts\n---\n- launchApp\n",
        )
        val plain = file("flows/logout.yaml", "appId: com.example.app\n---\n- launchApp\n")

        val flows = plan(named, plain).groups().single().getValue("flows").jsonArray.map { it.jsonObject }
            .associateBy { File(it.getValue("path").jsonPrimitive.content).name }

        assertThat(flows.getValue("login.yaml").toString().substringAfter("login.yaml\","))
            .isEqualTo(""""name":"Log in","tags":["smoke"],"properties":{"owner":"accounts"}}""")
        assertThat(flows.getValue("logout.yaml").getValue("name").jsonPrimitive.content).isEqualTo("logout")
        assertThat(flows.getValue("logout.yaml").keys).containsExactly("path", "name")
    }

    @Test
    fun `what the workspace asks of a run comes with the flows`() {
        val flows = file("workspace/login.yaml", "appId: com.example.app\n---\n- launchApp\n").parentFile
        file("workspace/config.yaml", "testOutputDir: results\nplatform:\n  ios:\n    snapshotKeyHonorModalViews: false\n")
        val plain = file("plain/login.yaml", "appId: com.example.app\n---\n- launchApp\n").parentFile

        val asked = plan(flows)

        assertThat(asked.getValue("output_dir").jsonPrimitive.content).isEqualTo("results")
        assertThat(asked.getValue("options").toString()).isEqualTo("""{"ios_snapshot_key_honor_modal_views":false}""")
        assertThat(plan(plain).keys).containsExactly("groups")
    }

    @Test
    fun `a flow for a browser says where it starts`() {
        val flow = plan(webFlow()).groups().single().getValue("flows").jsonArray.single().jsonObject

        assertThat(flow.getValue("url").jsonPrimitive.content).isEqualTo("https://example.com")
    }

    @Test
    fun `says of each flow of a workspace whether it is for a browser, the ones it orders too`() {
        /** For the flows of [workspace]: whether one is for a browser, and whether all are. */
        fun browserFlows(workspace: String): Pair<Boolean, Boolean> {
            val flows = plan(resourceFile("/workspaces/test_command_test/$workspace")).groups()
                .flatMap { group -> group.getValue("flows").jsonArray.map { it.jsonObject } }
            return flows.any { "url" in it } to (flows.isNotEmpty() && flows.all { "url" in it })
        }

        assertThat(browserFlows("00_mixed_web_mobile_flow_tests")).isEqualTo(true to false)
        assertThat(browserFlows("01_web_only")).isEqualTo(true to true)
        assertThat(browserFlows("02_mobile_only")).isEqualTo(false to false)
        assertThat(browserFlows("03_mixed_with_config_execution_order")).isEqualTo(true to false)
        // The configuration leaves the flows for a browser out.
        assertThat(browserFlows("04_web_only_with_config_execution_order")).isEqualTo(false to false)
    }

    @Test
    fun `the tags choose among the flows of a folder`() {
        val smoke = plan(taggedFlows()) { putJsonArray("include_tags") { add("smoke") } }
        val rest = plan(taggedFlows()) { putJsonArray("exclude_tags") { add("smoke") } }

        assertThat(smoke.groups().single().flowNames()).containsExactly("smoke.yaml")
        assertThat(rest.groups().single().flowNames()).containsExactly("regression.yaml")
    }

    @Test
    fun `the flows a workspace orders come first, as a group of their own`() {
        val ordered = file("ordered/config.yaml", "executionOrder:\n  continueOnFailure: false\n  flowsOrder:\n    - second\n    - first\n")
        file("ordered/first.yaml", "appId: com.example\n---\n- launchApp\n")
        file("ordered/second.yaml", "appId: com.example\n---\n- launchApp\n")
        file("ordered/third.yaml", "appId: com.example\n---\n- launchApp\n")

        val (sequence, rest) = plan(ordered.parentFile).groups()

        assertThat(sequence.flowNames()).containsExactly("second.yaml", "first.yaml").inOrder()
        assertThat(sequence.getValue("ordered").jsonPrimitive.boolean).isTrue()
        assertThat(sequence.getValue("stop_on_failure").jsonPrimitive.boolean).isTrue()
        assertThat(rest.flowNames()).containsExactly("third.yaml")
        assertThat(rest.getValue("ordered").jsonPrimitive.boolean).isFalse()
        assertThat(rest.getValue("stop_on_failure").jsonPrimitive.boolean).isFalse()
    }

    @Test
    fun `ordered flows go on after a failure unless the workspace says to stop`() {
        val ordered = file("ordered/config.yaml", "executionOrder:\n  flowsOrder:\n    - first\n")
        file("ordered/first.yaml", "appId: com.example\n---\n- launchApp\n")

        val sequence = plan(ordered.parentFile).groups().single()

        assertThat(sequence.flowNames()).containsExactly("first.yaml")
        assertThat(sequence.getValue("stop_on_failure").jsonPrimitive.boolean).isFalse()
    }

    @Test
    fun `several paths are one selection`() {
        val flows = plan(androidFlow(), webFlow()).groups().single().getValue("flows").jsonArray

        assertThat(flows).hasSize(2)
    }

    // ---- what is wrong ----

    @Test
    fun `flows are needed`() {
        assertThat(assertThrows<EngineApiError> { PlanMethod.plan(buildJsonObject {}) }.message).isEqualTo("flows is required")
    }

    @Test
    fun `a selection that leaves nothing to run is refused, in the planner's words`() {
        val message = refused(taggedFlows()) { putJsonArray("include_tags") { add("no-such-tag") } }

        assertThat(message).startsWith("Include / Exclude tags did not match any Flows")
    }

    @Test
    fun `a flow that cannot be read is refused`() {
        assertThat(refused(file("flow.yaml", "appId: com.example\n---\n- noSuchCommand\n"))).contains("noSuchCommand")
    }

    @Test
    fun `a path that is not there is refused`() {
        assertThat(refused(dir.resolve("nowhere").toFile())).contains("Flow path does not exist")
    }

    // ---- to run somewhere else ----

    @Test
    fun `a folder goes along whole, with its configuration told apart`() {
        val folder = file("ws/config.yaml", "flows:\n  - '*'\n").parentFile
        file("ws/flow.yaml", "appId: com.example\n---\n- launchApp\n")
        file("ws/scripts/setup.js", "output.ready = true\n")

        val workspace = plan(folder) { put("workspace", true) }.workspace()

        assertThat(workspace.getValue("root").jsonPrimitive.content).isEqualTo(folder.absolutePath)
        assertThat(workspace.fileNames()).containsExactly("flow.yaml", "scripts/setup.js")
        assertThat(workspace.getValue("config").jsonPrimitive.content).isEqualTo("flows:\n  - '*'\n")
    }

    @Test
    fun `a flow file goes along with the files it runs, and a configuration that selects it alone`() {
        val flow = file("ws/flows/main.yaml", "appId: com.example\n---\n- launchApp\n- runFlow: ../shared/login.yaml\n")
        file("ws/shared/login.yaml", "appId: com.example\n---\n- tapOn: Login\n")
        file("ws/flows/unrelated.yaml", "appId: com.example\n---\n- launchApp\n")

        val workspace = plan(flow) { put("workspace", true) }.workspace()

        assertThat(workspace.fileNames()).containsExactly("flows/main.yaml", "shared/login.yaml")
        assertThat(workspace.getValue("config").jsonPrimitive.content).isEqualTo("flows:\n  - 'flows/main.yaml'\n")
    }

    @Test
    fun `a configuration that was given goes along in place of the workspace's own`() {
        val folder = file("ws/config.yaml", "flows:\n  - '*'\n").parentFile
        file("ws/flow.yaml", "appId: com.example\n---\n- launchApp\n")
        val given = file("elsewhere/other.yaml", "flows:\n  - 'flow.yaml'\n")

        val workspace = plan(folder) {
            put("workspace", true)
            put("config", given.path)
        }.workspace()

        assertThat(workspace.getValue("config").jsonPrimitive.content).isEqualTo("flows:\n  - 'flow.yaml'\n")
    }

    @Test
    fun `the flows are given what was asked and what the engine adds`() {
        val env = plan(androidFlow()) {
            put("workspace", true)
            putJsonObject("env") { put("USERNAME", "ada") }
        }.workspace().getValue("env").jsonObject

        assertThat(env.getValue("USERNAME").jsonPrimitive.content).isEqualTo("ada")
        assertThat(env.getValue("MAESTRO_FILENAME").jsonPrimitive.content).isEqualTo("flow")
    }

    @Test
    fun `nothing about running somewhere else is said unless asked`() {
        assertThat(plan(androidFlow())).doesNotContainKey("workspace")
    }

    @Test
    fun `flows that are for the app pass its check`() {
        val flow = file("flow.yaml", "appId: com.example\n---\n- launchApp\n")

        assertThat(plan(flow) { put("app_id", "com.example") }.groups()).hasSize(1)
    }

    @Test
    fun `flows that are for another app are refused`() {
        val flow = file("flow.yaml", "appId: com.example\n---\n- launchApp\n")

        assertThat(refused(flow) { put("app_id", "com.other") })
            .isEqualTo("No flows in workspace match app ID 'com.other'. Found app IDs: com.example")
    }

    @Test
    fun `the app is checked against the flows the tags leave`() {
        val message = refused(taggedFlows()) {
            put("app_id", "com.nonexistent.app")
            putJsonArray("include_tags") { add("smoke") }
        }

        assertThat(message).startsWith("No flows in workspace match app ID 'com.nonexistent.app'")
    }

    @Test
    fun `flows for a browser are checked against where they start`() {
        assertThat(plan(webFlow()) { put("app_id", "https://example.com") }.groups()).hasSize(1)
        assertThat(refused(webFlow()) { put("app_id", "https://example.org") }).contains("No flows in workspace match app ID")
    }

    @Test
    fun `several paths cannot go somewhere else`() {
        assertThat(refused(androidFlow(), webFlow()) { put("workspace", true) })
            .isEqualTo("Flows that are to run somewhere else are given as one file or one folder")
    }
}
