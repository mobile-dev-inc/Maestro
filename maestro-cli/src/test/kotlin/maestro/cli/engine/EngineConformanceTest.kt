package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/**
 * Holds an engine to the engine API: what `README.md`, beside `EngineApi`, asks of every engine. The engine is
 * started and asked the way the client does it.
 *
 * It checks the engine this build ships. To check another, name the folder it is installed in, the one with
 * its `engine.properties`, in `MAESTRO_CONFORMANCE_ENGINE`, and when it reads flows written another way, a
 * folder of flows for it in `MAESTRO_CONFORMANCE_FLOWS`: see `src/test/resources/conformance`.
 *
 * What takes a device is checked when `MAESTRO_CONFORMANCE_DEVICE` names one that is up, and is skipped
 * otherwise, so that `./gradlew test` needs no device. The flows that run on it open no app.
 */
class EngineConformanceTest {

    @TempDir
    lateinit var dir: Path

    private val engine = Engine.load(
        Paths.get(System.getenv("MAESTRO_CONFORMANCE_ENGINE") ?: System.getProperty("maestro.engine2.dir"))
    )
    private val device: String? = System.getenv("MAESTRO_CONFORMANCE_DEVICE")?.takeIf { it.isNotBlank() }

    private val api = EngineApi(engine)
    private lateinit var flows: Path

    @BeforeEach
    fun copyFlows() {
        // A copy, so that nothing an engine writes lands among the sources.
        val source = System.getenv("MAESTRO_CONFORMANCE_FLOWS")?.let { Paths.get(it) }
            ?: Paths.get(javaClass.getResource("/conformance")!!.toURI())
        flows = dir.toRealPath().resolve("flows")
        Files.walk(source).use { paths ->
            paths.forEach { path ->
                val target = flows.resolve(source.relativize(path).toString())
                if (Files.isDirectory(path)) Files.createDirectories(target) else Files.copy(path, target)
            }
        }
    }

    @AfterEach
    fun close() = api.close()

    private fun ask(method: String, params: JsonObjectBuilder.() -> Unit = {}): JsonObject = api.call(method, buildJsonObject(params))

    private fun refused(method: String, params: JsonObjectBuilder.() -> Unit = {}): String =
        assertThrows<EngineApiException>("$method was answered") { ask(method, params) }.message.orEmpty()

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.number(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.list(key: String): List<JsonObject> = (this[key] as? JsonArray).orEmpty().map { it.jsonObject }

    private fun JsonObject.texts(key: String): List<String> = (this[key] as? JsonArray).orEmpty().map { (it as JsonPrimitive).content }

    // ---- how the two talk ----

    @Test
    fun `its stdout carries the API and nothing else, and it exits when its stdin is closed`() {
        val process = EngineProcess(engine).startApi()
        try {
            process.outputStream.bufferedWriter().apply {
                write("""{"id":41,"method":"no_such_method","params":{}}""" + "\n")
                write(
                    buildJsonObject {
                        put("id", 42)
                        put("method", "check_syntax")
                        putJsonObject("params") {
                            putJsonArray("files") { add("passing.yaml") }
                            put("cwd", flows.toString())
                        }
                    }.toString() + "\n"
                )
                flush()
            }

            val answers = HashMap<Long, JsonObject>()
            val reader = process.inputStream.bufferedReader()
            while (answers.size < 2) {
                val line = checkNotNull(reader.readLine()) { "the engine closed its stdout with requests unanswered" }
                // Every line is the API's: an answer, which names its request, or an event.
                val said = Json.parseToJsonElement(line).jsonObject
                val id = (said["id"] as? JsonPrimitive)?.longOrNull
                if (id != null) {
                    assertWithMessage(line).that(said.containsKey("result") xor said.containsKey("error")).isTrue()
                    answers[id] = said
                } else {
                    assertWithMessage(line).that(said.text("event")).isNotEmpty()
                }
            }
            // A method there is not is an error with something to say, and no reason to stop answering.
            assertThat(answers.getValue(41).getValue("error").jsonObject.text("message")).isNotEmpty()
            assertThat(answers.getValue(42)).containsKey("result")

            process.outputStream.close()
            assertWithMessage("the engine exits once its stdin is closed").that(process.waitFor(60, TimeUnit.SECONDS)).isTrue()
        } finally {
            process.destroyForcibly()
        }
    }

    @Test
    fun `a request it cannot carry out is an error with a message, and the ones after it are answered`() {
        val noDevice = "conformance-no-such-device"

        assertThat(refused("screenshot") { put("device", noDevice) }).isNotEmpty()
        assertThat(refused("hierarchy") { put("device", noDevice) }).isNotEmpty()
        // No flow could be run at all, which is an error of the request and not a flow that failed.
        assertThat(refused("run") { put("device", noDevice); put("flow", flows.resolve("passing.yaml").toString()); putJsonObject("env") {} })
            .isNotEmpty()
        assertThat(refused("plan") { putJsonArray("flows") { add(flows.resolve("nowhere.yaml").toString()) } }).isNotEmpty()

        assertThat(ask("check_syntax") { putJsonArray("files") { add("passing.yaml") }; put("cwd", flows.toString()) }.text("status"))
            .isEqualTo("clean")
    }

    // ---- devices ----

    @Test
    fun `devices says of each device what it is and whether it is up`() {
        val devices = ask("devices").list("devices")

        for (found in devices) {
            assertWithMessage("$found").that(found.text("device_id")).isNotEmpty()
            assertWithMessage("$found").that(found.text("name")).isNotNull()
            assertWithMessage("$found").that(found.text("platform")).isIn(listOf("android", "ios", "web"))
            assertWithMessage("$found").that(found.text("type")).isIn(listOf("real", "simulator", "emulator", "browser"))
            assertWithMessage("$found").that(found.flag("connected")).isNotNull()
            // Empty when not known, and there all the same.
            assertWithMessage("$found").that(found.text("model")).isNotNull()
            assertWithMessage("$found").that(found.text("os")).isNotNull()
        }
        if (device != null) {
            assertThat(devices.filter { it.flag("connected") == true }.map { it.text("device_id") }).contains(device)
        }
    }

    // ---- plan ----

    @Test
    fun `plan says which flows a workspace holds, what they declare, and which run first`() {
        val groups = ask("plan") { putJsonArray("flows") { add(flows.resolve("workspace").toString()) } }.list("groups")

        assertThat(groups).hasSize(2)
        val (first, rest) = groups
        assertThat(first.flag("ordered")).isTrue()
        assertThat(first.flag("stop_on_failure")).isTrue()
        assertThat(rest.flag("ordered")).isFalse()
        assertThat(rest.flag("stop_on_failure")).isNotNull()

        val ordered = first.list("flows").single()
        assertThat(Paths.get(ordered.text("path")!!).toRealPath()).isEqualTo(flows.resolve("workspace").resolve("first.yaml"))
        assertThat(ordered.text("name")).ignoringCase().isEqualTo("first")
        assertThat(ordered.texts("tags")).containsExactly("smoke")
        // Where a flow starts is said of a flow for a browser only.
        assertThat(ordered).doesNotContainKey("url")

        val other = rest.list("flows").single()
        assertThat(Paths.get(other.text("path")!!).toRealPath()).isEqualTo(flows.resolve("workspace").resolve("second.yaml"))
        assertThat(other.texts("tags")).containsExactly("regression")
        assertThat(other.getValue("properties").jsonObject.text("owner")).isEqualTo("conformance")
    }

    @Test
    fun `plan takes one file, and the tags choose among the flows of a folder`() {
        fun names(plan: JsonObject) = plan.list("groups").flatMap { it.list("flows") }.map { Paths.get(it.text("path")!!).fileName.toString() }

        val one = ask("plan") { putJsonArray("flows") { add(flows.resolve("passing.yaml").toString()) } }
        assertThat(names(one)).containsExactly("passing.yaml")
        assertThat(one.list("groups").single().list("flows").single().text("name")).isEqualTo("Passing")
        assertThat(one.list("groups").single().flag("ordered")).isFalse()

        val workspace = flows.resolve("workspace").toString()
        val smoke = ask("plan") { putJsonArray("flows") { add(workspace) }; putJsonArray("include_tags") { add("smoke") } }
        val notSmoke = ask("plan") { putJsonArray("flows") { add(workspace) }; putJsonArray("exclude_tags") { add("smoke") } }
        assertThat(names(smoke)).containsExactly("first.yaml")
        assertThat(names(notSmoke)).containsExactly("second.yaml")
    }

    @Test
    fun `plan says what it takes to run the flows somewhere else`() {
        val asked = ask("plan") {
            putJsonArray("flows") { add(flows.resolve("workspace").toString()) }
            putJsonObject("env") { put("GREETING", "hello") }
            put("workspace", true)
        }

        val workspace = asked.getValue("workspace").jsonObject
        assertThat(Paths.get(workspace.text("root")!!).toRealPath()).isEqualTo(flows.resolve("workspace"))
        val files = workspace.texts("files").map { Paths.get(it) }
        for (file in files) {
            assertWithMessage("$file").that(file.isAbsolute).isTrue()
            assertWithMessage("$file").that(Files.isRegularFile(file)).isTrue()
        }
        // The flows, and what they read.
        assertThat(files.map { flows.resolve("workspace").relativize(it.toRealPath()).toString().replace('\\', '/') })
            .containsAtLeast("first.yaml", "second.yaml", "scripts/greet.js")
        // What the flows are given, with whatever the engine adds to it.
        assertThat(workspace.getValue("env").jsonObject.text("GREETING")).isEqualTo("hello")
    }

    // ---- check_syntax ----

    @Test
    fun `check_syntax answers a report to print, and how the check went`() {
        fun check(vararg files: String, stdin: String? = null) = ask("check_syntax") {
            putJsonArray("files") { files.forEach { add(it) } }
            put("cwd", flows.toString())
            stdin?.let { put("stdin", it) }
        }

        val clean = check("passing.yaml", "failing.yaml")
        assertThat(clean.text("status")).isEqualTo("clean")
        assertThat(clean.text("output")).isNotNull()

        val problems = check("passing.yaml", "broken.yaml")
        assertThat(problems.text("status")).isEqualTo("problems")
        // The report names a file as the user named it.
        assertThat(problems.text("output")).contains("broken.yaml")

        assertThat(check("nowhere.yaml").text("status")).isEqualTo("unreadable")

        assertThat(check("-", stdin = Files.readString(flows.resolve("passing.yaml"))).text("status")).isEqualTo("clean")
        assertThat(check("-", stdin = Files.readString(flows.resolve("broken.yaml"))).text("status")).isEqualTo("problems")
    }

    // ---- on a device ----

    private fun onDevice(): String {
        assumeTrue(device != null, "MAESTRO_CONFORMANCE_DEVICE names no device")
        return device!!
    }

    @Test
    fun `screenshot is a picture of the screen, and hierarchy says something of it`() {
        val device = onDevice()
        val connected = CopyOnWriteArrayList<JsonObject>()
        api.onEvent { if (it.name == "connected") connected += it.data }

        val image = Base64.getDecoder().decode(ask("screenshot") { put("device", device) }.text("image"))
        val picture = ImageIO.read(ByteArrayInputStream(image))
        assertWithMessage("the screenshot is a PNG or a JPEG").that(formatOf(image)).isIn(listOf("png", "jpeg"))
        assertThat(picture.width).isGreaterThan(0)
        assertThat(picture.height).isGreaterThan(0)

        assertThat(ask("hierarchy") { put("device", device) }.text("hierarchy")).isNotEmpty()

        // The device was connected to once, by the first request that named it, and the engine said so.
        val told = connected.single()
        assertThat(told.text("device_id")).isNotEmpty()
        assertThat(told.text("platform")).isIn(listOf("android", "ios", "web"))
        assertThat(told.text("type")).isIn(listOf("real", "simulator", "emulator", "browser"))
    }

    /** Which kind of picture [bytes] start as, by the first of them. */
    private fun formatOf(bytes: ByteArray): String? {
        val start = bytes.take(8).map { it.toInt() and 0xff }
        return when {
            start == listOf(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) -> "png"
            start.take(3) == listOf(0xff, 0xd8, 0xff) -> "jpeg"
            else -> null
        }
    }

    /** One `run`: its answer, and the events that came with it, in the order they came. */
    private class Ran(val answer: JsonObject, val events: List<EngineEvent>) {
        val flow: JsonObject get() = events.single { it.name == "flow" }.data

        /** Every command the flow lists, however deep. */
        fun listed(): List<JsonObject> {
            fun under(command: JsonObject): List<JsonObject> =
                listOf(command) + listOf("on_start", "commands", "on_complete").flatMap { key ->
                    (command[key] as? JsonArray).orEmpty().flatMap { under(it.jsonObject) }
                }
            return listOf("on_start", "commands", "on_complete").flatMap { key -> (flow[key] as? JsonArray).orEmpty().flatMap { under(it.jsonObject) } }
        }

        /** The last status told of the command called [id]. */
        fun status(id: String): String? =
            events.filter { it.name == "command" && (it.data["id"] as? JsonPrimitive)?.content == id }
                .mapNotNull { (it.data["status"] as? JsonPrimitive)?.contentOrNull }
                .lastOrNull()
    }

    private fun run(params: JsonObjectBuilder.() -> Unit): Ran {
        val events = CopyOnWriteArrayList<EngineEvent>()
        val answer = api.call("run", buildJsonObject { put("device", onDevice()); params() }) { events += it }
        return Ran(answer, events).also(::checkEvents)
    }

    /** What holds of the events of any run. */
    private fun checkEvents(ran: Ran) {
        // The flow is told of once, before any of its commands.
        assertThat(ran.events.count { it.name == "flow" }).isAtMost(1)
        if (ran.events.none { it.name == "flow" }) return
        assertThat(ran.events.first { it.name == "flow" || it.name == "command" }.name).isEqualTo("flow")
        assertThat(ran.flow.text("name")).isNotEmpty()

        val listed = ran.listed()
        for (command in listed) {
            assertWithMessage("$command").that(command.text("id")).isNotEmpty()
            assertWithMessage("$command").that(command.text("text")).isNotNull()
        }
        val ids = listed.map { it.text("id")!! }
        assertThat(ids).containsNoDuplicates()

        val introduced = ids.toMutableSet()
        for (event in ran.events.filter { it.name == "command" }) {
            val id = event.data.text("id")
            assertWithMessage("${event.data}").that(id).isNotEmpty()
            // A command the flow did not list says what it is the first time it is told of.
            if (introduced.add(id!!)) assertWithMessage("${event.data}").that(event.data.text("text")).isNotNull()
            event.data.text("status")?.let { status ->
                assertWithMessage("${event.data}").that(status).isIn(listOf("pending", "running", "completed", "failed", "warned", "skipped"))
            }
        }
    }

    @Test
    fun `run runs a flow, tells of its commands as they run, and says that it passed`() {
        val artifacts = dir.resolve("artifacts")

        val ran = run {
            put("flow", flows.resolve("passing.yaml").toString())
            putJsonObject("env") { put("GREETING", "hello") }
            put("artifacts", artifacts.toString())
        }

        assertWithMessage("${ran.answer}").that(ran.answer.text("status")).isEqualTo("passed")
        assertThat((ran.answer.getValue("duration_ms") as JsonPrimitive).longOrNull).isAtLeast(0)
        assertThat(ran.answer).doesNotContainKey("error")
        assertThat(ran.flow.text("name")).isEqualTo("Passing")
        // Each command the flow shows ran, and ended well.
        val shown = ran.flow.list("commands").filter { it.flag("hidden") != true }
        assertThat(shown).isNotEmpty()
        for (command in shown) assertWithMessage("$command").that(ran.status(command.text("id")!!)).isEqualTo("completed")
    }

    @Test
    fun `run gives the flow what the request gives it, and takes a flow that is in no file`() {
        val text = Files.readString(flows.resolve("passing.yaml"))

        val given = run { put("yaml", text); putJsonObject("env") { put("GREETING", "hello") } }
        val notGiven = run { put("yaml", text); putJsonObject("env") { put("GREETING", "goodbye") } }

        assertWithMessage("${given.answer}").that(given.answer.text("status")).isEqualTo("passed")
        assertWithMessage("${notGiven.answer}").that(notGiven.answer.text("status")).isEqualTo("failed")
    }

    @Test
    fun `a flow whose command fails has failed, and says at which command`() {
        val ran = run { put("flow", flows.resolve("failing.yaml").toString()); putJsonObject("env") {} }

        assertThat(ran.answer.text("status")).isEqualTo("failed")
        val error = ran.answer.getValue("error").jsonObject
        assertThat(error.text("message")).isNotEmpty()
        val failedAt = error.text("command")
        assertThat(ran.listed().map { it.text("id") }).contains(failedAt)
        assertThat(ran.status(failedAt!!)).isEqualTo("failed")
        // The second of its three commands, and the third did not complete.
        val shown = ran.flow.list("commands").filter { it.flag("hidden") != true }.map { it.text("id")!! }
        assertThat(shown).hasSize(3)
        assertThat(failedAt).isEqualTo(shown[1])
        assertThat(ran.status(shown[0])).isEqualTo("completed")
        assertThat(ran.status(shown[2])).isNotEqualTo("completed")
    }

    @Test
    fun `run records the screen to the file it is given, and says when that began and how long it went on`() {
        fun recorded(flow: String, status: String) {
            val file = dir.resolve("$flow.mp4")
            val asked = System.currentTimeMillis()
            val ran = run {
                put("flow", flows.resolve("$flow.yaml").toString())
                putJsonObject("env") { put("GREETING", "hello") }
                put("recording", file.toString())
            }
            val answered = System.currentTimeMillis()

            assertWithMessage("${ran.answer}").that(ran.answer.text("status")).isEqualTo(status)
            // The file is whole by now: an MP4 of H.264 video, with what it shows and what describes it.
            assertWithMessage("$file was written").that(Files.exists(file)).isTrue()
            val boxes = boxesOf(file)
            assertWithMessage("the boxes of $file").that(boxes.map { it.kind }).containsAtLeast("ftyp", "moov", "mdat")
            assertWithMessage("the video of $file is H.264").that(boxes.single { it.kind == "moov" }.holds("avc1", "avc3")).isTrue()
            val recording = ran.answer.getValue("recording").jsonObject
            val startedAt = recording.number("started_at")
            val durationMs = recording.number("duration_ms")
            assertWithMessage("$recording").that(startedAt).isNotNull()
            assertWithMessage("$recording").that(durationMs).isNotNull()
            // It began after it was asked for, and had ended before the answer came.
            assertWithMessage("$recording").that(startedAt!!).isAtLeast(asked)
            assertWithMessage("$recording").that(durationMs!!).isAtLeast(0)
            assertWithMessage("$recording").that(startedAt + durationMs).isAtMost(answered)
        }

        recorded("passing", "passed")
        // A flow that failed was recorded all the same.
        recorded("failing", "failed")
    }

    /** A box of an MP4 file: its kind, and what is in it. */
    private class Box(val kind: String, private val content: ByteArray) {
        /** Whether one of [names] is written somewhere in it. */
        fun holds(vararg names: String): Boolean = names.any { String(content, Charsets.ISO_8859_1).contains(it) }
    }

    /** The boxes an MP4 [file] is made of, in order. A file that is no MP4 has none it could be read by. */
    private fun boxesOf(file: Path): List<Box> {
        val boxes = mutableListOf<Box>()
        RandomAccessFile(file.toFile(), "r").use { bytes ->
            var at = 0L
            while (at + 8 <= bytes.length()) {
                bytes.seek(at)
                val declared = bytes.readInt().toLong() and 0xffffffffL
                val kind = ByteArray(4).also(bytes::readFully).toString(Charsets.ISO_8859_1)
                // A size of 1 says the real one follows, in eight bytes, and 0 that the box is the rest of the file.
                val header = if (declared == 1L) 16 else 8
                val size = when (declared) {
                    1L -> if (at + 16 <= bytes.length()) bytes.readLong() else break
                    0L -> bytes.length() - at
                    else -> declared
                }
                if (size < header || at + size > bytes.length()) break
                // Only what describes the video is looked into, and that is small.
                val content = if (kind == "moov") ByteArray((size - header).toInt()).also(bytes::readFully) else ByteArray(0)
                boxes += Box(kind, content)
                at += size
            }
        }
        return boxes
    }

    @Test
    fun `a flow that cannot be read has failed, at no command`() {
        val ran = run { put("flow", flows.resolve("broken.yaml").toString()); putJsonObject("env") {} }

        assertThat(ran.answer.text("status")).isEqualTo("failed")
        val error = ran.answer.getValue("error").jsonObject
        assertThat(error.text("message")).isNotEmpty()
        assertThat(error).doesNotContainKey("command")
    }
}
