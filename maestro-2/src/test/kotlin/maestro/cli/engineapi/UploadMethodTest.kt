package maestro.cli.engineapi

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import maestro.device.CPU_ARCHITECTURE
import maestro.device.DeviceSpec
import maestro.device.serialization.DeviceSpecModule
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

/** `prepare_upload`: what the client asks of the engine to send flows to Maestro Cloud. */
class UploadMethodTest {

    @TempDir
    lateinit var dir: Path

    /** The folder of the last upload, which is the client's to make: a new one for each. */
    private lateinit var uploadDir: Path

    private fun prepare(
        flows: File,
        app: File? = null,
        appBinaryId: String? = null,
        more: JsonObjectBuilder.() -> Unit = {},
    ): JsonObject {
        uploadDir = Files.createTempDirectory(dir, "upload")
        return UploadMethod.prepare(buildJsonObject {
            put("flows", flows.path)
            put("dir", uploadDir.toString())
            app?.let { put("app_file", it.path) }
            appBinaryId?.let { put("app_binary_id", it) }
            more()
        })
    }

    private fun refused(
        flows: File,
        app: File? = null,
        appBinaryId: String? = null,
        more: JsonObjectBuilder.() -> Unit = {},
    ): String = assertThrows<EngineApiError> { prepare(flows, app, appBinaryId, more) }.message!!

    private fun resourceFile(path: String): File = File(javaClass.getResource(path)!!.toURI())

    private fun androidFlow(): File = resourceFile("/workspaces/cloud_test/android/flow.yaml")
    private fun iosFlow(): File = resourceFile("/workspaces/cloud_test/ios/flow.yaml")
    private fun webFlow(): File = resourceFile("/workspaces/cloud_test/web/flow.yaml")
    private fun taggedFlows(): File = resourceFile("/workspaces/cloud_test/tagged")
    private fun iosApp(): File = resourceFile("/apps/test-ios.zip")

    /** The app of [iosApp] as the folder it is built as. */
    private fun iosAppFolder(): File {
        ZipFile(iosApp()).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                val target = dir.resolve(entry.name)
                if (entry.isDirectory) {
                    Files.createDirectories(target)
                } else {
                    Files.createDirectories(target.parent)
                    zip.getInputStream(entry).use { Files.copy(it, target) }
                }
            }
        }
        return dir.resolve("SimpleWebViewApp.app").toFile()
    }

    /** A flow for an app of [appId]. */
    private fun flowFor(appId: String): File =
        dir.resolve("flow.yaml").toFile().also { it.writeText("appId: $appId\n---\n- launchApp\n") }

    private fun entries(archive: File): List<String> =
        ZipFile(archive).use { zip -> zip.entries().asSequence().map { it.name }.toList() }

    // ---- what to send ----

    @Test
    fun `the flows are archived, and an app that is an archive is sent as it is`() {
        val upload = prepare(iosFlow(), iosApp())

        val workspace = File(upload.getValue("workspace").jsonPrimitive.content)
        assertThat(workspace.toPath()).isEqualTo(uploadDir.resolve("workspace.zip"))
        assertThat(entries(workspace)).contains("flow.yaml")
        assertThat(upload.getValue("app").jsonPrimitive.content).isEqualTo(iosApp().path)
        assertThat(upload.getValue("web").jsonPrimitive.boolean).isFalse()
    }

    @Test
    fun `an app that is a folder is archived`() {
        val upload = prepare(iosFlow(), iosAppFolder())

        val sent = File(upload.getValue("app").jsonPrimitive.content)
        assertThat(sent.toPath()).isEqualTo(uploadDir.resolve("SimpleWebViewApp.app.zip"))
        assertThat(entries(sent)).contains("SimpleWebViewApp.app/Info.plist")
    }

    @Test
    fun `an app that the cloud has already is not sent, nor looked at`() {
        assertThat(prepare(androidFlow(), appBinaryId = "app_binary_1")).doesNotContainKey("app")
    }

    @Test
    fun `where a browser's flows start is sent in place of an app`() {
        val upload = prepare(webFlow())

        assertThat(upload.getValue("web").jsonPrimitive.boolean).isTrue()
        val manifest = File(upload.getValue("app").jsonPrimitive.content)
        assertThat(manifest.toPath()).isEqualTo(uploadDir.resolve("manifest.json"))
        assertThat(manifest.readText()).contains("https://example.com")
    }

    @Test
    fun `the flows run with what was given and what the engine adds`() {
        val upload = prepare(iosFlow(), iosApp()) {
            putJsonObject("env") { put("USERNAME", "ada") }
        }

        val env = upload.getValue("env").jsonObject
        assertThat(env.getValue("USERNAME").jsonPrimitive.content).isEqualTo("ada")
        assertThat(env).containsKey("MAESTRO_FILENAME")
    }

    @Test
    fun `flows for an app that come with none are left for the client to refuse`() {
        val upload = prepare(androidFlow()) {
            // Not looked at either: there is no app for it to be wrong for.
            put("device_os", "system-images;android-34;google_apis_playstore;arm64-v8a")
        }

        assertThat(upload.getValue("web").jsonPrimitive.boolean).isFalse()
        assertThat(upload).doesNotContainKey("app")
        assertThat(upload).doesNotContainKey("device_spec")
        assertThat(entries(File(upload.getValue("workspace").jsonPrimitive.content))).contains("flow.yaml")
    }

    // ---- what is wrong ----

    @Test
    fun `flows that leave nothing to run are refused`() {
        val message = refused(taggedFlows(), iosApp()) {
            putJsonArray("include_tags") { add("no-such-tag") }
        }

        assertThat(message).startsWith("Upload aborted. Received error when evaluating flow(s):\n\n")
        assertThat(message).contains("Include / Exclude tags did not match any Flows")
    }

    @Test
    fun `flows that cannot be run are refused before it matters that there is no app`() {
        val unrunnable = dir.resolve("flow.yaml").toFile().also { it.writeText("appId: com.example\n---\n- noSuchCommand\n") }

        assertThat(refused(unrunnable)).startsWith("Upload aborted. Received error when evaluating flow(s):\n\n")
    }

    @Test
    fun `flows that are for another app are refused`() {
        val message = refused(flowFor("com.nonexistent.app"), iosApp())

        assertThat(message).contains("No flows in workspace match app ID")
    }

    @Test
    fun `a file that is no app is refused`() {
        val noApp = dir.resolve("notes.zip").toFile().also { it.writeText("not an app") }

        assertThat(refused(iosFlow(), noApp)).contains("Could not determine platform")
    }

    @Test
    fun `the app is checked against the flows the tags leave`() {
        val upload = prepare(taggedFlows(), iosApp()) {
            putJsonArray("include_tags") { add("smoke") }
        }

        assertThat(upload).containsKey("workspace")
    }

    @Test
    fun `flows and a folder to write into are needed`() {
        assertThat(assertThrows<EngineApiError> { UploadMethod.prepare(buildJsonObject {}) }.message).isEqualTo("flows is required")
        assertThat(assertThrows<EngineApiError> { UploadMethod.prepare(buildJsonObject { put("flows", iosFlow().path) }) }.message)
            .isEqualTo("dir is required")
    }

    // ---- device_os (a whole Android system image) ----

    @Test
    fun `a whole system image as device_os comes back as the device to ask for`() {
        val upload = prepare(androidFlow(), appBinaryId = "app_binary_1") {
            put("device_os", "system-images;android-34;google_apis_playstore;arm64-v8a")
            put("device_model", "pixel_6")
        }

        // As the cloud reads it: with the module that puts the system image on the wire.
        val spec = jacksonObjectMapper().registerModule(DeviceSpecModule())
            .readValue(upload.getValue("device_spec").toString(), DeviceSpec::class.java)
        assertThat(spec).isEqualTo(
            DeviceSpec.Android(
                model = "pixel_6",
                os = "android-34",
                systemImageOverride = "system-images;android-34;google_apis_playstore;arm64-v8a",
                cpuArchitecture = CPU_ARCHITECTURE.ARM64,
            )
        )
    }

    @Test
    fun `a version as device_os, or none, leaves the device to the loose fields`() {
        val version = prepare(androidFlow(), appBinaryId = "app_binary_1") { put("device_os", "android-34") }
        val none = prepare(androidFlow(), appBinaryId = "app_binary_1")

        assertThat(version).doesNotContainKey("device_spec")
        assertThat(none).doesNotContainKey("device_spec")
    }

    @Test
    fun `a whole Android system image for an app that is not Android is refused`() {
        val message = refused(iosFlow(), iosApp()) {
            put("device_os", "system-images;android-34;google_apis_playstore;arm64-v8a")
        }

        assertThat(message).contains("system-images;android-34;google_apis_playstore;arm64-v8a")
        assertThat(message).contains("iOS")
    }
}
