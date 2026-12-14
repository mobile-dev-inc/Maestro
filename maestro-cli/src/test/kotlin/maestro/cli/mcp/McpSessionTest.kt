package maestro.cli.mcp

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.add
import maestro.cli.analytics.PostHogStandIn
import maestro.cli.cloud.writeIosApp
import maestro.cli.engine.FakeEngineApi
import maestro.cli.engine.WindowsArguments
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Base64
import java.util.Properties
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.imageio.ImageIO

/**
 * An MCP session with `maestro mcp` as it is run: the client as a JVM of its own, speaking MCP on its stdin
 * and stdout, in front of an engine whose API answers with something fixed, and of a stand-in for Maestro Cloud.
 */
class McpSessionTest {

    @TempDir
    lateinit var dir: Path

    private val engineDir get() = dir.resolve("lib").resolve("maestro-engine-2")
    private val report get() = dir.resolve("report.properties")
    private val requests get() = dir.resolve("requests.txt")
    private val stopped get() = dir.resolve("stopped.txt")
    private val requests3 get() = dir.resolve("requests.txt.3")
    private val maestro3Dir get() = dir.resolve("state").resolve("maestro").resolve("engines").resolve("maestro-engine-3")
    private val stderr get() = dir.resolve("stderr.txt")

    private val cloud = PostHogStandIn()
    private lateinit var server: Process
    private lateinit var toServer: BufferedWriter
    private lateinit var fromServer: BufferedReader
    private var nextId = 0L

    @BeforeEach
    fun installEngine() {
        Files.createDirectories(engineDir)
        Files.writeString(
            engineDir.resolve("engine.properties"),
            "main-class=${FakeEngineApi::class.java.name}\n",
        )
        JarOutputStream(Files.newOutputStream(engineDir.resolve("fake-engine.jar"))).use { jar ->
            val classFile = FakeEngineApi::class.java.name.replace('.', '/') + ".class"
            jar.putNextEntry(JarEntry(classFile))
            FakeEngineApi::class.java.classLoader.getResourceAsStream(classFile)!!.use { it.copyTo(jar) }
            jar.closeEntry()
        }
    }

    /** Installs a second fake engine where the client looks for Maestro 3. It writes what it is asked to [requests3]. */
    private fun installMaestro3() {
        Files.createDirectories(maestro3Dir)
        Files.writeString(maestro3Dir.resolve("engine.properties"), "main-class=${FakeEngineApi::class.java.name}\njvm-args=-Dfake.engine=3\n")
        Files.copy(engineDir.resolve("fake-engine.jar"), maestro3Dir.resolve("fake-engine.jar"))
    }

    private fun methods(requests: Path): List<String> =
        if (!Files.exists(requests)) emptyList()
        else Files.readAllLines(requests).map { Json.parseToJsonElement(it).jsonObject.getValue("method").jsonPrimitive.content }

    @AfterEach
    fun stop() {
        if (::server.isInitialized) {
            // The engine ends when the server does, and writes down that it did. The folder it writes in is
            // removed after the test, so it is waited for.
            val engines = server.descendants().toList()
            server.destroyForcibly()
            engines.forEach { engine -> runCatching { engine.onExit().get(10, TimeUnit.SECONDS) } }
        }
        cloud.close()
    }

    @Test
    fun `the server offers its tools`() {
        val initialized = startSession("mcp", "--no-viewer")

        assertThat(initialized.getValue("serverInfo").jsonObject.getValue("name").jsonPrimitive.content).isEqualTo("maestro")
        assertThat(initialized.getValue("instructions").jsonPrimitive.content).isEqualTo(INSTRUCTIONS)
        val tools = request("tools/list").getValue("tools").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertThat(tools).containsExactly(
            "list_devices", "take_screenshot", "run", "inspect_screen", "cheat_sheet", "open_maestro_viewer",
            "list_cloud_devices", "run_on_cloud", "get_cloud_run_status", "describe_cloud_run",
        ).inOrder()
    }

    @Test
    fun `where Maestro 3 is installed, the server has its tools, and each flow is run by the engine it is written for`() {
        installMaestro3()
        val three = Files.createDirectories(dir.resolve("three").resolve("flows"))
        Files.writeString(dir.resolve("three").resolve("config.yaml"), "version: 3\n")
        Files.writeString(three.resolve("login.yaml"), "a flow")
        Files.writeString(Files.createDirectories(dir.resolve("two")).resolve("login.yaml"), "a flow")
        writeIosApp(dir.resolve("app.zip"))

        val initialized = startSession("mcp", "--no-viewer")

        assertThat(initialized.getValue("instructions").jsonPrimitive.content).isEqualTo(INSTRUCTIONS_WITH_MAESTRO_3)
        val tools = request("tools/list").getValue("tools").jsonArray.map { it.jsonObject }
        assertThat(tools.map { it.getValue("name").jsonPrimitive.content }).containsExactly(
            "list_devices", "take_screenshot", "run", "inspect_screen", "inspect_screen3", "cheat_sheet", "cheat_sheet3", "open_maestro_viewer",
            "list_cloud_devices", "run_on_cloud", "get_cloud_run_status", "describe_cloud_run",
        ).inOrder()
        val run = tools.single { it.getValue("name").jsonPrimitive.content == "run" }
        assertThat(run.getValue("inputSchema").jsonObject.getValue("properties").jsonObject.keys).contains("version")
        // Nothing has asked for Maestro 3 yet, so it has not been started.
        assertThat(Files.exists(requests3)).isFalse()

        // The syntax of Maestro 3 and the screen as it reads it are the Maestro 3 engine's own.
        val syntax = call("cheat_sheet3")
        assertThat(syntax.isError).isFalse()
        assertThat(syntax.text).isEqualTo("The syntax of fake engine 3")
        assertThat(call("inspect_screen3") { put("device_id", "fake-1") }.text).isEqualTo("""{"elements":[],"engine":3}""")
        assertThat(call("inspect_screen") { put("device_id", "fake-1") }.text).isEqualTo("""{"elements":[]}""")
        assertThat(methods(requests3)).containsExactly("syntax", "hierarchy").inOrder()
        assertThat(methods(requests)).containsExactly("hierarchy")

        // Inline YAML belongs to no workspace: Maestro 2 runs it unless the call says otherwise.
        assertThat(call("run") { put("device_id", "fake-1"); put("yaml", "- tapOn: Search") }.isError).isFalse()
        assertThat(methods(requests)).containsExactly("hierarchy", "run").inOrder()
        assertThat(call("run") { put("device_id", "fake-1"); put("yaml", "- tap: Search"); put("version", 3) }.isError).isFalse()
        assertThat(methods(requests3)).containsExactly("syntax", "hierarchy", "run").inOrder()
        val both = call("run") { put("device_id", "fake-1"); put("dir", "three/flows"); put("version", 3) }
        assertThat(both.isError).isTrue()
        assertThat(both.text).startsWith("`version` is only valid with `yaml`")

        // Files and folders are run by the engine their workspace names.
        assertThat(call("run") { put("device_id", "fake-1"); put("dir", "three/flows") }.isError).isFalse()
        assertThat(call("run") { put("device_id", "fake-1"); putJsonArray("files") { add("three/flows/login.yaml") } }.isError).isFalse()
        assertThat(methods(requests3)).containsExactly("syntax", "hierarchy", "run", "plan", "run", "run").inOrder()
        assertThat(call("run") { put("device_id", "fake-1"); putJsonArray("files") { add("two/login.yaml") } }.isError).isFalse()
        assertThat(methods(requests)).containsExactly("hierarchy", "run", "run").inOrder()
        val mixed = call("run") { put("device_id", "fake-1"); putJsonArray("files") { add("two/login.yaml"); add("three/flows/login.yaml") } }
        assertThat(mixed.isError).isTrue()
        assertThat(mixed.text).startsWith("Failed to run flow: These flows are written for different versions of Maestro")

        // An upload asks the engine the flows are written for about them.
        val before = methods(requests3).size
        val upload = call("run_on_cloud") { put("app_file", "app.zip"); put("flows", "three/flows"); put("project_id", "proj_1") }
        assertThat(upload.isError).isFalse()
        assertThat(methods(requests3).drop(before)).containsExactly("plan", "plan")
        assertThat(methods(requests)).hasSize(3)
    }

    @Test
    fun `without Maestro 3, a call that asks for it says that it is not installed`() {
        Files.writeString(Files.createDirectories(dir.resolve("three")).resolve("config.yaml"), "version: 3\n")
        Files.writeString(dir.resolve("three").resolve("login.yaml"), "a flow")
        startSession("mcp", "--no-viewer")

        val tools = request("tools/list").getValue("tools").jsonArray.map { it.jsonObject }
        val run = tools.single { it.getValue("name").jsonPrimitive.content == "run" }
        assertThat(run.getValue("inputSchema").jsonObject.getValue("properties").jsonObject.keys).doesNotContain("version")

        val inline = call("run") { put("device_id", "fake-1"); put("yaml", "- tap: Search"); put("version", 3) }
        assertThat(inline.isError).isTrue()
        assertThat(inline.text).startsWith("Failed to run flow: `version: 3` asks for Maestro 3, and Maestro 3 is not installed.")
        val folder = call("run") { put("device_id", "fake-1"); put("dir", "three") }
        assertThat(folder.isError).isTrue()
        assertThat(folder.text).startsWith("Failed to run flow: These flows are written for Maestro 3")
        assertThat(folder.text).contains("Maestro looks for it in $maestro3Dir")
        assertThat(Files.exists(requests)).isFalse()
    }

    @Test
    fun `what a tool answers is what the engine said`() {
        startSession("mcp", "--no-viewer")

        val devices = call("list_devices")
        assertThat(devices.isError).isFalse()
        assertThat(Json.parseToJsonElement(devices.text).jsonObject.getValue("devices").jsonArray.first().toString())
            .isEqualTo("""{"device_id":"fake-1","name":"Fake Phone","platform":"android","type":"emulator","connected":true}""")

        val hierarchy = call("inspect_screen") { put("device_id", "fake-1") }
        assertThat(hierarchy.isError).isFalse()
        assertThat(hierarchy.text).isEqualTo("""{"elements":[]}""")

        val run = call("run") { put("device_id", "fake-1"); put("yaml", "- tapOn: Search") }
        assertThat(run.isError).isFalse()
        val ran = Json.parseToJsonElement(run.text).jsonObject
        // The flow's commands, of which the first is its configuration.
        assertThat(ran.without("env_vars").toString())
            .isEqualTo("""{"success":true,"device_id":"fake-1","commands_executed":3,"message":"Flow executed successfully"}""")
    }

    @Test
    fun `flows are run one at a time, in the order the engine plans them, and the tool says what came of each`() {
        for (folder in listOf("flows", "ordered-flows")) {
            val flows = Files.createDirectories(dir.resolve(folder))
            listOf("a-login.yaml", "b-failing.yaml", "c-logout.yaml").forEach { Files.writeString(flows.resolve(it), "a flow") }
        }
        startSession("mcp", "--no-viewer")
        fun JsonObject.flows() = getValue("results").jsonArray.map { result ->
            result as JsonObject
            Paths.get(result.getValue("file").jsonPrimitive.content).fileName.toString() to result.without("file").toString()
        }

        // What a flow is given is what the agent named and the MAESTRO variables of the server's environment.
        val inline = call("run") {
            put("device_id", "fake-1")
            put("yaml", "- tapOn: Search")
            putJsonObject("env") { put("GREETING", "hi") }
        }
        val given = Json.parseToJsonElement(inline.text).jsonObject.getValue("env_vars").jsonObject
        assertThat(given.getValue("GREETING").jsonPrimitive.content).isEqualTo("hi")
        assertThat(given.getValue("MAESTRO_CLI_NO_ANALYTICS").jsonPrimitive.content).isEqualTo("1")
        val asked = Json.parseToJsonElement(Files.readAllLines(requests).single()).jsonObject.getValue("params").jsonObject
        assertThat(asked.getValue("env").jsonObject).isEqualTo(given)
        assertThat(asked.keys).containsExactly("device", "yaml", "env")

        // A flow that fails, or that cannot be read, fails the tool with what was wrong.
        val failed = call("run") { put("device_id", "fake-1"); put("yaml", "failing") }
        assertThat(failed.isError).isTrue()
        assertThat(failed.text).isEqualTo("Failed to run flow: Element not found: Search")
        val unreadable = call("run") { put("device_id", "fake-1"); put("yaml", "unreadable") }
        assertThat(unreadable.text).isEqualTo("Failed to run flow: Config Section Required")
        val noDevice = call("run") { put("device_id", "missing"); put("yaml", "- tapOn: Search") }
        assertThat(noDevice.text).isEqualTo("Failed to run flow: Device with id missing is not connected")

        // Files are run in the order given, each as a run of its own.
        val files = call("run") {
            put("device_id", "fake-1")
            putJsonArray("files") { add("flows/c-logout.yaml"); add("flows/b-failing.yaml") }
        }
        assertThat(files.isError).isTrue()
        val ofFiles = Json.parseToJsonElement(files.text).jsonObject
        assertThat(ofFiles.without("results", "env_vars").toString()).isEqualTo(
            """{"success":false,"device_id":"fake-1","total_flows":2,"total_commands_executed":3,"message":"Some flows failed to execute"}"""
        )
        assertThat(ofFiles.flows()).containsExactly(
            "c-logout.yaml" to """{"success":true,"commands_executed":3,"message":"Flow executed successfully"}""",
            "b-failing.yaml" to """{"success":false,"error":"Element not found: Search","message":"Flow execution failed"}""",
        ).inOrder()

        // A file that is not there is the tool's to find: the engine is not asked.
        val before = Files.readAllLines(requests).size
        val missing = call("run") { put("device_id", "fake-1"); putJsonArray("files") { add("flows/nowhere.yaml") } }
        assertThat(missing.isError).isTrue()
        assertThat(missing.text).startsWith("Files not found: ")
        assertThat(missing.text).endsWith(Paths.get("flows", "nowhere.yaml").toString())
        assertThat(Files.readAllLines(requests)).hasSize(before)

        // A folder's flows are the engine's to name, and run past one that fails unless the engine says to stop there.
        val folder = Json.parseToJsonElement(call("run") { put("device_id", "fake-1"); put("dir", "flows") }.text).jsonObject
        assertThat(folder.flows().map { it.first }).containsExactly("a-login.yaml", "b-failing.yaml", "c-logout.yaml").inOrder()
        val ordered = Json.parseToJsonElement(call("run") { put("device_id", "fake-1"); put("dir", "ordered-flows") }.text).jsonObject
        assertThat(ordered.flows().map { it.first }).containsExactly("a-login.yaml", "b-failing.yaml").inOrder()
        assertThat(ordered.getValue("total_flows").jsonPrimitive.content).isEqualTo("2")
        assertThat(Files.readAllLines(requests).drop(before).map { Json.parseToJsonElement(it).jsonObject.getValue("method").jsonPrimitive.content })
            .containsExactly("plan", "run", "run", "run", "plan", "run", "run").inOrder()

        val passing = Files.createDirectories(dir.resolve("passing-flows"))
        Files.writeString(passing.resolve("a-login.yaml"), "a flow")
        val passed = call("run") { put("device_id", "fake-1"); put("dir", "passing-flows") }
        assertThat(passed.isError).isFalse()
        assertThat(Json.parseToJsonElement(passed.text).jsonObject.without("results", "env_vars").toString()).isEqualTo(
            """{"success":true,"device_id":"fake-1","total_flows":1,"total_commands_executed":3,"message":"All flows executed successfully"}"""
        )
    }

    @Test
    fun `the cloud tools talk to Maestro Cloud themselves, and ask the engine about the flows they upload`() {
        writeIosApp(dir.resolve("app.zip"))
        Files.writeString(Files.createDirectories(dir.resolve("flows")).resolve("login.yaml"), "a flow")
        startSession("mcp", "--no-viewer")

        val cloudDevices = call("list_cloud_devices")
        assertThat(cloudDevices.isError).isFalse()
        assertThat(cloudDevices.text).isEqualTo(
            """{"devices":[{"platform":"ios","model":"iPhone 16","supported_os":["18.2"]},""" +
                """{"platform":"android","model":"Pixel 9","supported_os":["35","34"]}]}"""
        )
        assertThat(Files.exists(requests)).isFalse()

        val run = call("run_on_cloud") {
            put("app_file", "app.zip")
            put("flows", "flows")
            put("project_id", "proj_1")
            put("device_os", "android-34")
        }
        assertThat(run.isError).isFalse()
        val submitted = Json.parseToJsonElement(run.text).jsonObject
        assertThat(submitted.getValue("upload_id").jsonPrimitive.content).isEqualTo("upload-1")
        assertThat(submitted.getValue("project_id").jsonPrimitive.content).isEqualTo("proj_1")

        // The engine is asked about the flows, then whether they are for the app.
        assertThat(Files.readAllLines(requests).map { Json.parseToJsonElement(it).jsonObject.getValue("method").jsonPrimitive.content })
            .containsExactly("plan", "plan")
        val upload = cloud.uploads().single()
        assertThat(upload.project).isEqualTo("proj_1")
        assertThat(upload.authorization).isEqualTo("Bearer the-key")
        assertThat(upload.request).containsEntry("deviceOs", "android-34")
        assertThat(upload.files.keys).containsExactly("workspace", "app_binary")
        assertThat(upload.files.getValue("workspace")).contains("login.yaml")

        // What the engine finds wrong is said in its words, and nothing more is sent.
        Files.createDirectories(dir.resolve("other-app-flows"))
        val refused = call("run_on_cloud") {
            put("app_file", "app.zip")
            put("flows", "other-app-flows")
            put("project_id", "proj_1")
        }
        assertThat(refused.isError).isTrue()
        assertThat(refused.text).isEqualTo("No flows in workspace match app ID")
        assertThat(cloud.uploads()).hasSize(1)
    }

    @Test
    fun `what goes wrong is told in the engine's words, or in the server's when it never reached the engine`() {
        startSession("mcp", "--no-viewer")

        val notConnected = call("inspect_screen") { put("device_id", "missing") }
        assertThat(notConnected.isError).isTrue()
        assertThat(notConnected.text).isEqualTo("Failed to inspect screen: Device with id missing is not connected")

        val cloud = call("describe_cloud_run")
        assertThat(cloud.isError).isTrue()
        assertThat(cloud.text).isEqualTo("run_id is required")

        val invalid = call("run") { put("device_id", "fake-1") }
        assertThat(invalid.isError).isTrue()
        assertThat(invalid.text).isEqualTo("Exactly one of `yaml`, `files`, or `dir` must be provided")
        assertThat(Files.readString(requests)).doesNotContain("\"run\"")
    }

    @Test
    fun `a screenshot comes back as a jpeg that fits a vision model`() {
        startSession("mcp", "--no-viewer")

        val image = toolResult("take_screenshot") { put("device_id", "fake-1") }.getValue("content").jsonArray.single().jsonObject

        assertThat(image.getValue("type").jsonPrimitive.content).isEqualTo("image")
        assertThat(image.getValue("mimeType").jsonPrimitive.content).isEqualTo("image/jpeg")
        val jpeg = ImageIO.read(ByteArrayInputStream(Base64.getDecoder().decode(image.getValue("data").jsonPrimitive.content)))
        assertThat(jpeg.width to jpeg.height).isEqualTo(2000 to 1000)
    }

    @Test
    fun `paths are resolved in the working directory before the engine sees them`() {
        val workspace = Files.createDirectories(dir.resolve("work space")).toRealPath()
        startSession("mcp", "--no-viewer", "--working-dir", workspace.toString())

        Files.writeString(workspace.resolve("app.zip"), "an app")
        Files.writeString(Files.createDirectories(workspace.resolve("flows")).resolve("login.yaml"), "a flow")

        call("run") { put("device_id", "fake-1"); putJsonArray("files") { add("flows/login.yaml") } }
        call("run_on_cloud") { put("app_file", "app.zip"); put("flows", "flows"); put("project_id", "proj_1") }

        val asked = Files.readAllLines(requests).map { Json.parseToJsonElement(it).jsonObject.getValue("params").jsonObject }
        assertThat(asked[0].getValue("flow").jsonPrimitive.content)
            .isEqualTo(workspace.resolve("flows").resolve("login.yaml").toString())
        assertThat(asked[1].getValue("flows").jsonArray.single().jsonPrimitive.content).isEqualTo(workspace.resolve("flows").toString())
    }

    @Test
    fun `the viewer shows the engine's devices and what a run is doing`() {
        val port = ServerSocket(0).use { it.localPort }
        startSession("mcp", "--viewer-port", port.toString())
        val viewer = "http://127.0.0.1:$port"

        // The first tool answer tells the agent where the viewer is.
        val first = toolResult("list_devices").getValue("content").jsonArray
        assertThat(first.first().jsonObject.getValue("text").jsonPrimitive.content).contains("Maestro Viewer is available at $viewer/")
        assertThat(Files.readString(stderr)).contains("mcp_viewer_ready $viewer")

        assertThat(get("$viewer/")).contains("<html")
        assertThat(get("$viewer/api/device/targets"))
            .isEqualTo("""{"devices":[{"platform":"android","deviceType":"android","deviceId":"fake-1"}]}""")

        val events = (URL("$viewer/api/events/stream").openConnection() as HttpURLConnection).apply { readTimeout = 30_000 }
        events.inputStream.bufferedReader().use { stream ->
            assertThat(stream.readLine()).isEqualTo(": ready")
            /** What the page is told, up to the first event that holds [last]. */
            fun toldUntil(last: String): List<String> {
                val told = mutableListOf<String>()
                do {
                    told += generateSequence { stream.readLine() }.first { it.startsWith("data: ") }.removePrefix("data: ")
                } while (last !in told.last())
                return told
            }
            fun row(id: Int, yaml: String, depth: Int, status: String, error: String? = null) =
                """{"commandId":"$id","yaml":"$yaml","depth":$depth,"status":"$status","errorMessage":${error?.let { "\"$it\"" }}}"""

            // A browser, which the viewer shows no screen of. The page reads the run as snapshots of the
            // commands that were written in the flow, and the tap as something to draw.
            call("run") { put("device_id", "chromium"); put("yaml", "- tapOn: Search") }
            val passing = toldUntil(row(2, "runFlow: back.yaml", 0, "completed"))
            assertThat(passing.take(3)).containsExactly(
                """{"type":"maestro.connected","platform":"web","deviceType":null,"deviceId":"chromium"}""",
                """{"type":"maestro.flow_state","commands":[${row(1, "tapOn: Search", 0, "pending")},""" +
                    """${row(2, "runFlow: back.yaml", 0, "pending")},${row(3, "back", 1, "pending")}]}""",
                """{"type":"maestro.flow_state","commands":[${row(1, "tapOn: Search", 0, "started")},""" +
                    """${row(2, "runFlow: back.yaml", 0, "pending")},${row(3, "back", 1, "pending")}]}""",
            ).inOrder()
            assertThat(passing).containsAtLeast(
                """{"type":"driver.tap","status":"started","point":{"x":0.5,"y":0.25}}""",
                """{"type":"driver.tap","status":"completed","point":{"x":0.5,"y":0.25}}""",
            ).inOrder()
            assertThat(passing.last()).isEqualTo(
                """{"type":"maestro.flow_state","commands":[${row(1, "tapOn: Search", 0, "completed")},""" +
                    """${row(2, "runFlow: back.yaml", 0, "completed")},${row(3, "back", 1, "completed")}]}"""
            )

            // The next run's commands are numbered on from the last one's, and what a failure leaves unrun is skipped.
            call("run") { put("device_id", "chromium"); put("yaml", "failing") }
            val failing = toldUntil(""""status":"failed"""")
            assertThat(failing.last()).isEqualTo(
                """{"type":"maestro.flow_state","commands":[${row(4, "tapOn: Search", 0, "failed", "Element not found: Search")},""" +
                    """${row(5, "runFlow: back.yaml", 0, "skipped")},${row(6, "back", 1, "skipped")}]}"""
            )
        }
    }

    @Test
    fun `the session's end is the engine's end`() {
        startSession("mcp", "--no-viewer")
        call("list_devices")
        val engine = server.children().findFirst().get()

        toServer.close()

        assertThat(server.waitFor(60, TimeUnit.SECONDS)).isTrue()
        assertThat(server.exitValue()).isEqualTo(0)
        assertThat(engine.isAlive).isFalse()
        assertThat(Files.exists(stopped)).isTrue()
        // The engine's API takes no command line: what was typed is the client's to read.
        val started = Properties().apply { Files.newInputStream(report).use(::load) }
        assertThat(started.getProperty("args")).isEqualTo("0")
    }

    @Test
    fun `options may come before the command, and leave stdout to the protocol`() {
        val initialized = startSession("--verbose", "--no-ansi", "-p", "android", "--device", "fake-1", "mcp", "--no-viewer")

        assertThat(initialized.getValue("serverInfo").jsonObject.getValue("name").jsonPrimitive.content).isEqualTo("maestro")
        assertThat(call("list_devices").isError).isFalse()
        toServer.close()
        assertThat(server.waitFor(60, TimeUnit.SECONDS)).isTrue()
        assertThat(server.exitValue()).isEqualTo(0)
    }

    @Test
    fun `an option the command does not have is a usage error`() {
        server = start("--verbose", "mcp", "--help")

        assertThat(server.waitFor(60, TimeUnit.SECONDS)).isTrue()
        assertThat(server.exitValue()).isEqualTo(2)
        assertThat(Files.readString(stderr)).contains("Unknown option: '--help'")
        assertThat(Files.readString(stderr))
            .contains("Usage: maestro mcp [--no-viewer] [--viewer-port=<viewerPort>] [--working-dir=<workingDir>]")
        assertThat(server.inputStream.readAllBytes()).isEmpty()
    }

    private fun JsonObject.without(vararg keys: String) = JsonObject(filterKeys { it !in keys })

    private class ToolAnswer(val text: String, val isError: Boolean)

    private fun call(tool: String, arguments: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): ToolAnswer {
        val result = toolResult(tool, arguments)
        return ToolAnswer(
            text = result.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content,
            isError = result["isError"]?.jsonPrimitive?.boolean ?: false,
        )
    }

    private fun toolResult(tool: String, arguments: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): JsonObject =
        request("tools/call") {
            put("name", tool)
            putJsonObject("arguments", arguments)
        }

    /** Starts the server and opens the session. Returns what the server says of itself. */
    private fun startSession(vararg arguments: String): JsonObject {
        server = start(*arguments)
        toServer = server.outputStream.bufferedWriter()
        fromServer = server.inputStream.bufferedReader()
        val initialized = request("initialize") {
            put("protocolVersion", "2025-03-26")
            putJsonObject("capabilities") {}
            putJsonObject("clientInfo") { put("name", "test"); put("version", "1") }
        }
        send(buildJsonObject { put("jsonrpc", "2.0"); put("method", "notifications/initialized") })
        return initialized
    }

    private fun request(method: String, params: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): JsonObject {
        val id = ++nextId
        send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                putJsonObject("params", params)
            }
        )
        while (true) {
            val line = fromServer.readLine() ?: error("the server closed its stdout. Its stderr:\n" + Files.readString(stderr))
            val message = Json.parseToJsonElement(line).jsonObject
            if (message["id"]?.jsonPrimitive?.long == id) {
                return message["result"]?.jsonObject ?: error("the server answered $method with: $line")
            }
        }
    }

    private fun send(message: JsonObject) {
        toServer.write(message.toString())
        toServer.write("\n")
        toServer.flush()
    }

    private fun get(url: String): String = URL(url).openStream().use { it.readBytes().toString(Charsets.UTF_8) }

    private fun start(vararg arguments: String): Process {
        val windows = System.getProperty("os.name").startsWith("Windows")
        val java = Paths.get(System.getProperty("java.home"), "bin", if (windows) "java.exe" else "java").toString()
        val rest = listOf(
            "-classpath", System.getProperty("java.class.path"),
            "-Dmaestro.engine2.dir=$engineDir",
            "-Duser.home=${dir.resolve("home")}",
            "maestro.cli.MainKt",
        ) + arguments
        val builder = ProcessBuilder(listOf(java) + if (windows) rest.map(WindowsArguments::quote) else rest)
            .directory(dir.toFile())
            .redirectError(stderr.toFile())
        builder.environment().apply {
            keys.removeAll(setOf("JAVA_OPTS", "MAESTRO_OPTS", "MAESTRO_CLOUD_API_URL"))
            // The server reaches none of the services a real run talks to, and saves no state outside this test's folder.
            put("MAESTRO_API_URL", cloud.url)
            put("MAESTRO_CLOUD_API_KEY", "the-key")
            put("MAESTRO_CLI_NO_ANALYTICS", "1")
            put("MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED", "true")
            put("MAESTRO_DISABLE_UPDATE_CHECK", "true")
            put("XDG_STATE_HOME", dir.resolve("state").toString())
            put("FAKE_ENGINE_REPORT", report.toString())
            put("FAKE_ENGINE_REQUESTS", requests.toString())
            put("FAKE_ENGINE_STOPPED", stopped.toString())
        }
        return builder.start()
    }
}
