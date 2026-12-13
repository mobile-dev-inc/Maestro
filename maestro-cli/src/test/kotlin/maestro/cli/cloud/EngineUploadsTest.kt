package maestro.cli.cloud

import com.google.common.truth.Truth.assertThat
import maestro.cli.CliError
import maestro.cli.engine.EngineApiException
import maestro.cli.engine.FlowPlan
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

/** An upload as the client prepares it from what an engine says of the flows. */
class EngineUploadsTest {

    @TempDir
    lateinit var dir: Path

    /** What the engine was asked, in order. */
    private val asked = mutableListOf<FlowPlan.Request>()

    private val flows: Path by lazy {
        Files.createDirectories(dir.resolve("flows/nested"))
        Files.writeString(dir.resolve("flows/login.yaml"), "a flow")
        Files.writeString(dir.resolve("flows/nested/setup.js"), "a script")
        dir.resolve("flows")
    }

    /** An engine that plans [flows] as one flow, for a browser when [url] is given, and refuses with [refusal]. */
    private fun uploads(
        url: String? = null,
        config: String? = "flows:\n  - '*'\n",
        refusal: (FlowPlan.Request) -> String? = { null },
    ) = EngineUploads { request ->
        asked += request
        refusal(request)?.let { throw EngineApiException(it) }
        FlowPlan(
            groups = listOf(FlowPlan.Group(stopOnFailure = false, flows = listOf(FlowPlan.Flow(flows.resolve("login.yaml"), url)))),
            workspace = FlowPlan.Workspace(
                root = flows,
                files = listOf(flows.resolve("login.yaml"), flows.resolve("nested/setup.js")),
                config = config,
                env = request.env + ("MAESTRO_FILENAME" to "flows"),
            ).takeIf { request.workspace },
        )
    }

    private fun request(
        app: File? = null,
        appBinaryId: String? = null,
        deviceOs: String? = null,
        deviceModel: String? = null,
        deviceLocale: String? = null,
    ) = UploadPreparer.Request(
        flows = flows.toFile(),
        appFile = app,
        appBinaryId = appBinaryId,
        includeTags = listOf("smoke"),
        env = mapOf("USERNAME" to "ada"),
        deviceOs = deviceOs,
        deviceModel = deviceModel,
        deviceLocale = deviceLocale,
    )

    private fun out(): Path = Files.createTempDirectory(dir, "upload")

    private fun iosApp(bundleId: String = "com.example.app"): File = writeIosApp(dir.resolve("app.zip"), bundleId).toFile()

    private fun entries(archive: Path): Map<String, String> = ZipFile(archive.toFile()).use { zip ->
        zip.entries().asSequence().filterNot { it.isDirectory }
            .associate { it.name to zip.getInputStream(it).readBytes().decodeToString() }
    }

    // ---- what to send ----

    @Test
    fun `the files the engine names are archived at their places, with the configuration it gives`() {
        val out = out()

        val upload = uploads().prepare(request(iosApp()), out)

        assertThat(upload.workspace).isEqualTo(out.resolve("workspace.zip"))
        assertThat(entries(upload.workspace)).containsExactly(
            "login.yaml", "a flow",
            "nested/setup.js", "a script",
            "config.yaml", "flows:\n  - '*'\n",
        )
    }

    @Test
    fun `a workspace with nothing to configure is archived without a configuration`() {
        val upload = uploads(config = null).prepare(request(iosApp()), out())

        assertThat(entries(upload.workspace).keys).containsExactly("login.yaml", "nested/setup.js")
    }

    @Test
    fun `the flows run with what the engine says they are given`() {
        val upload = uploads().prepare(request(iosApp()), out())

        assertThat(upload.env).containsExactly("USERNAME", "ada", "MAESTRO_FILENAME", "flows")
    }

    @Test
    fun `the engine is asked for the flows as they were given, then to check them against the app`() {
        uploads().prepare(request(iosApp("com.example.ios")), out())

        assertThat(asked).hasSize(2)
        asked.forEach {
            assertThat(it.flows).containsExactly(flows.toFile())
            assertThat(it.includeTags).containsExactly("smoke")
            assertThat(it.env).containsExactly("USERNAME", "ada")
            assertThat(it.workspace).isTrue()
        }
        assertThat(asked.map { it.appId }).containsExactly(null, "com.example.ios").inOrder()
    }

    @Test
    fun `an app that is an archive is sent as it is`() {
        val app = iosApp()

        val upload = uploads().prepare(request(app), out())

        assertThat(upload.app).isEqualTo(app)
        assertThat(upload.forBrowser).isFalse()
    }

    @Test
    fun `an app that the cloud has already is not sent, nor checked against`() {
        val upload = uploads().prepare(request(appBinaryId = "app_binary_1"), out())

        assertThat(upload.app).isNull()
        assertThat(asked.map { it.appId }).containsExactly(null)
    }

    @Test
    fun `where a browser's flows start is sent in place of an app, and checked against`() {
        val out = out()

        val upload = uploads(url = "https://example.com").prepare(request(), out)

        assertThat(upload.forBrowser).isTrue()
        assertThat(upload.app!!.toPath()).isEqualTo(out.resolve("manifest.json"))
        assertThat(upload.app!!.readText()).isEqualTo("{\n    \"url\": \"https://example.com\"\n}")
        assertThat(asked.map { it.appId }).containsExactly(null, "https://example.com").inOrder()
    }

    @Test
    fun `flows for an app that come with none are left for the caller to refuse`() {
        // Not looked at either: there is no app for it to be wrong for.
        val upload = uploads().prepare(request(deviceOs = "system-images;android-34;google_apis;arm64-v8a"), out())

        assertThat(upload.forBrowser).isFalse()
        assertThat(upload.app).isNull()
        assertThat(upload.deviceSpec).isNull()
        assertThat(entries(upload.workspace)).containsKey("login.yaml")
        assertThat(asked).hasSize(1)
    }

    // ---- what is wrong ----

    @Test
    fun `flows that cannot be run abort the upload, in the engine's words`() {
        val uploads = uploads(refusal = { "Include / Exclude tags did not match any Flows" })

        assertThat(assertThrows<CliError> { uploads.prepare(request(iosApp()), out()) }.message)
            .isEqualTo("Upload aborted. Received error when evaluating flow(s):\n\nInclude / Exclude tags did not match any Flows")
    }

    @Test
    fun `flows that are for another app are refused, in the engine's words`() {
        val uploads = uploads(refusal = { request -> request.appId?.let { "No flows in workspace match app ID '$it'" } })

        assertThat(assertThrows<CliError> { uploads.prepare(request(iosApp("com.example.ios")), out()) }.message)
            .isEqualTo("No flows in workspace match app ID 'com.example.ios'")
    }

    @Test
    fun `a file that is no app is refused`() {
        val noApp = Files.writeString(dir.resolve("notes.zip"), "not an app").toFile()

        assertThat(assertThrows<CliError> { uploads().prepare(request(noApp), out()) }.message)
            .isEqualTo("Could not determine platform. Provide a valid --app-file or --app-binary-id.")
    }

    // ---- --device-os as a whole Android system image ----

    @Test
    fun `a whole system image is asked for as a device, with the cloud's defaults left out`() {
        val upload = uploads().prepare(
            request(appBinaryId = "app_binary_1", deviceOs = "system-images;android-34;google_apis_playstore;arm64-v8a", deviceLocale = "en_US"),
            out(),
        )

        assertThat(upload.deviceSpec.toString()).isEqualTo(
            """{"platform":"ANDROID","model":"pixel_6","os":"android-34","systemImage":"system-images;android-34;google_apis_playstore;arm64-v8a"}"""
        )
    }

    @Test
    fun `a model, a locale and an architecture that are not the cloud's defaults are asked for`() {
        val upload = uploads().prepare(
            request(
                appBinaryId = "app_binary_1",
                deviceOs = "system-images;android-35;google_apis;x86_64",
                deviceModel = "pixel_9",
                deviceLocale = "de-DE",
            ),
            out(),
        )

        assertThat(upload.deviceSpec.toString()).isEqualTo(
            """{"platform":"ANDROID","model":"pixel_9","os":"android-35","systemImage":"system-images;android-35;google_apis;x86_64",""" +
                """"locale":{"code":"de_DE","platform":"ANDROID"},"cpuArchitecture":"X86_64"}"""
        )
    }

    @Test
    fun `a version as the device OS, or none, leaves the device to the loose fields`() {
        assertThat(uploads().prepare(request(appBinaryId = "app_binary_1", deviceOs = "android-34"), out()).deviceSpec).isNull()
        assertThat(uploads().prepare(request(appBinaryId = "app_binary_1"), out()).deviceSpec).isNull()
    }

    @Test
    fun `a whole Android system image for an app that is not Android is refused`() {
        val image = "system-images;android-34;google_apis_playstore;arm64-v8a"

        assertThat(assertThrows<CliError> { uploads().prepare(request(iosApp(), deviceOs = image), out()) }.message)
            .isEqualTo("--device-os is a full Android system image ($image) but the app is iOS.")
    }

    @Test
    fun `a system image that is not whole, or for an architecture the cloud has not, is refused`() {
        fun refused(image: String) =
            assertThrows<CliError> { uploads().prepare(request(appBinaryId = "app_binary_1", deviceOs = image), out()) }.message

        assertThat(refused("system-images;android-34")).isEqualTo("systemImage must be a full 'system-images;<os>;<tag>;<abi>' string")
        assertThat(refused("system-images;android-34;google_apis;x86"))
            .isEqualTo("systemImage abi segment (x86) must match cpuArchitecture (arm64-v8a)")
    }
}
