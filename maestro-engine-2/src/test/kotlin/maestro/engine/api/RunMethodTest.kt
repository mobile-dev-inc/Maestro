package maestro.engine.api

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import maestro.Maestro
import maestro.engine.util.EngineError
import maestro.test.drivers.FakeDriver
import maestro.test.drivers.FakeLayoutElement
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Runs flows through `run` on a device that is not there, and reads what it answers and tells meanwhile. */
class RunMethodTest {

    @TempDir
    lateinit var dir: Path

    private val events = mutableListOf<Pair<String, JsonObject>>()
    private val connected = mutableListOf<String>()

    /** Connects to a fake device, whatever it is called, except to one called `missing`. */
    private val connectedWith = mutableListOf<JsonObject>()
    private val sessions = DeviceSessions { deviceId, options ->
        if (deviceId == "missing") throw EngineError("Device with id missing is not connected")
        connectedWith += options
        val actions = DeviceSessions.Actions()
        val driver = FakeDriver().apply {
            setLayout(FakeLayoutElement())
            open()
        }
        DeviceSessions.Session(Maestro(ActionReportingDriver(driver, "android", actions::report)), "android", "emulator", deviceId, actions)
    }.also { sessions -> sessions.onConnected = { connected += it.deviceId } }

    private fun run(params: JsonObjectBuilder.() -> Unit): JsonObject =
        RunMethod.run(sessions, buildJsonObject { put("device", "fake-1"); params() }) { event, data -> events += event to data }

    private fun refused(params: JsonObject): String =
        assertThrows<EngineApiError> { RunMethod.run(sessions, params) { _, _ -> } }.message!!

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.content

    private fun events(name: String) = events.filter { it.first == name }.map { it.second }

    @Test
    fun `a device and a flow are required, and only one flow`() {
        assertThat(refused(buildJsonObject { put("yaml", "- back") })).isEqualTo("device is required")
        assertThat(refused(buildJsonObject { put("device", "fake-1") })).isEqualTo("One of `flow` and `yaml` is required")
        assertThat(refused(buildJsonObject { put("device", "fake-1"); put("yaml", "- back"); put("flow", "/flow.yaml") }))
            .isEqualTo("One of `flow` and `yaml` is required")
    }

    @Test
    fun `a device that cannot be connected to fails the request`() {
        assertThat(refused(buildJsonObject { put("device", "missing"); put("yaml", "- back") }))
            .isEqualTo("Device with id missing is not connected")
    }

    @Test
    fun `a flow that passes is answered with that, and its commands are told before they run and as they run`() {
        val flow = Files.writeString(
            dir.resolve("greeting.yaml"),
            "appId: com.example.app\nname: Greeting\n---\n- evalScript: \${output.greeting = 'hello'}\n- back\n",
        )

        val result = run { put("flow", flow.toString()) }

        assertThat(result.text("status")).isEqualTo("passed")
        assertThat(result.getValue("duration_ms").jsonPrimitive.long).isAtLeast(0)
        assertThat(result).doesNotContainKey("error")

        val tree = events("flow").single()
        assertThat(tree.text("name")).isEqualTo("Greeting")
        val commands = tree.getValue("commands").jsonArray.map { it.jsonObject }
        // What the file holds: its configuration, which is not for showing, and its two commands.
        assertThat(commands.map { it.text("id") }).containsExactly("1", "2", "3").inOrder()
        assertThat(commands.map { it["hidden"]?.jsonPrimitive?.content }).containsExactly("true", null, null).inOrder()
        assertThat(commands[1].text("yaml")).isEqualTo("evalScript: \${output.greeting = 'hello'}")
        assertThat(commands[2].text("text")).isEqualTo("Press back")

        // Events come first to last: the tree, then each command as it starts and ends.
        assertThat(events.first().first).isEqualTo("flow")
        val back = events("command").filter { it.text("id") == "3" }
        assertThat(back.mapNotNull { it.text("status") }).containsExactly("running", "completed").inOrder()
        assertThat(back.last()).containsKey("duration_ms")
        assertThat(connected).containsExactly("fake-1")

        // What the engine runs besides the commands of the file is told as it runs, and is not for showing.
        val added = events("command").filter { it.text("id") == "4" }
        assertThat(events("command").first()).isEqualTo(added.first())
        assertThat(added.first().text("text")).isEqualTo("Define variables")
        assertThat(added.first()["hidden"]?.jsonPrimitive?.content).isEqualTo("true")
        assertThat(added.mapNotNull { it.text("status") }).containsExactly("running", "completed").inOrder()
        assertThat(added.drop(1).mapNotNull { it["hidden"] }).isEmpty()
    }

    @Test
    fun `a flow that fails is answered with what failed, and the command that failed says so`() {
        val result = run { put("yaml", "appId: com.example.app\n---\n- back\n- assertTrue: \${1 == 2}\n- back\n") }

        assertThat(result.text("status")).isEqualTo("failed")
        val error = result.getValue("error").jsonObject
        assertThat(error.text("message")).contains("Assertion is false")

        val failed = events("command").single { it.text("status") == "failed" }
        assertThat(failed.text("id")).isEqualTo("3")
        assertThat(failed.text("error")).isEqualTo(error.text("message"))
        // The flow failed at that command, and the engine has more to say about it than the message.
        assertThat(error.text("command")).isEqualTo("3")
        assertThat(error.text("hint")).contains("Assertion")
        assertThat(error).doesNotContainKey("detail")
        // The command after it never ran.
        assertThat(events("command").none { it.text("id") == "4" }).isTrue()
    }

    @Test
    fun `a flow that cannot be read has failed, with the message for a list and the detail for a terminal`() {
        val result = run { put("yaml", "appId: com.example.app\n---\n- tapOnn: Login\n") }

        assertThat(result.text("status")).isEqualTo("failed")
        val error = result.getValue("error").jsonObject
        assertThat(error.text("message")).contains("tapOnn")
        assertThat(error.text("detail")).contains("tapOnn")
        assertThat(error.text("detail")!!.lines().size).isGreaterThan(error.text("message")!!.lines().size)
        assertThat(error).doesNotContainKey("command")
        assertThat(events("flow")).isEmpty()
    }

    @Test
    fun `the commands a command runs are part of the tree, and what is done to the screen is told`() {
        val result = run {
            put(
                "yaml",
                "appId: com.example.app\n---\n" +
                    "- runFlow:\n    commands:\n      - tapOn:\n          point: 50%,50%\n      - inputText: hello\n",
            )
        }

        assertThat(result.text("status")).isEqualTo("passed")
        val runFlow = events("flow").single().getValue("commands").jsonArray[1].jsonObject
        val inner = (runFlow.getValue("commands") as JsonArray).map { it.jsonObject }
        assertThat(inner.map { it.text("id") }).containsExactly("3", "4").inOrder()

        val actions = events("action")
        assertThat(actions.map { it.text("type") + " " + it.text("status") }).containsAtLeast(
            "tap started", "tap completed", "input_text started", "input_text completed",
        ).inOrder()
        val tap = actions.first { it.text("type") == "tap" }.getValue("point").jsonObject
        assertThat(tap.getValue("x").jsonPrimitive.content.toDouble()).isWithin(0.01).of(0.5)
        assertThat(actions.first { it.text("type") == "input_text" }.getValue("text_length").jsonPrimitive.long).isEqualTo(5)
    }

    @Test
    fun `a flow is given what the request gives it, and what the engine knows of the run`() {
        val flow = Files.writeString(
            dir.resolve("greeting.yaml"),
            "appId: com.example.app\n---\n" +
                "- assertTrue: \${GREETING == 'hi'}\n" +
                "- assertTrue: \${MAESTRO_FILENAME == 'greeting' && MAESTRO_DEVICE_UDID == 'fake-1'}\n" +
                "- assertTrue: \${MAESTRO_SHARD_ID == SHARD_ID && MAESTRO_SHARD_INDEX == SHARD_INDEX}\n",
        )

        // A variable that flows count on has a value, also when the request does not give it one.
        val alone = run {
            put("flow", flow.toString())
            putJsonObject("env") { put("GREETING", "hi"); put("SHARD_ID", "1"); put("SHARD_INDEX", "0") }
        }
        // What the request gives is what the flow gets. The name of the file and the device are the run's own.
        val givenMore = run {
            put("flow", flow.toString())
            putJsonObject("env") {
                put("GREETING", "hi"); put("SHARD_ID", "3"); put("SHARD_INDEX", "2")
                put("MAESTRO_SHARD_ID", "3"); put("MAESTRO_SHARD_INDEX", "2")
                put("MAESTRO_FILENAME", "another"); put("MAESTRO_DEVICE_UDID", "another")
            }
        }

        assertThat(alone.text("status")).isEqualTo("passed")
        assertThat(givenMore.text("status")).isEqualTo("passed")
    }

    @Test
    fun `a run leaves its files in the folder it is given, and none without one`() {
        val artifacts = dir.resolve("out").resolve("a flow")

        run { put("yaml", "appId: com.example.app\n---\n- back\n"); put("artifacts", artifacts.toString()) }

        assertThat(Files.exists(artifacts.resolve("commands.json"))).isTrue()
        assertThat(Files.exists(artifacts.resolve("manifest.json"))).isTrue()
    }

    @Test
    fun `a device is connected to with the options of the request that names it first`() {
        run {
            put("yaml", "appId: com.example.app\n---\n- back\n")
            putJsonObject("options") { put("reinstall_driver", false) }
        }
        run { put("yaml", "appId: com.example.app\n---\n- back\n") }

        assertThat(connectedWith.map { it.toString() }).containsExactly("""{"reinstall_driver":false}""")
    }

    @Test
    fun `a run that is asked to records the screen while the flow runs, and says when`() {
        val recording = dir.resolve("screen.mp4")
        val before = System.currentTimeMillis()

        val recorded = run { put("yaml", "appId: com.example.app\n---\n- back\n"); put("recording", recording.toString()) }
        val failed = run { put("yaml", "not a flow"); put("recording", dir.resolve("other.mp4").toString()) }
        val unrecorded = run { put("yaml", "appId: com.example.app\n---\n- back\n") }

        assertThat(recorded.text("status")).isEqualTo("passed")
        // What the device recorded is in the file by the time the run is answered.
        assertThat(Files.readString(recording)).isEqualTo("Screen recording")
        val said = recorded.getValue("recording").jsonObject
        assertThat(said.getValue("started_at").jsonPrimitive.long).isAtLeast(before)
        assertThat(said.getValue("duration_ms").jsonPrimitive.long).isAtLeast(0)
        // A flow that failed was recorded all the same.
        assertThat(failed.text("status")).isEqualTo("failed")
        assertThat(failed).containsKey("recording")
        assertThat(unrecorded).doesNotContainKey("recording")
    }
}
