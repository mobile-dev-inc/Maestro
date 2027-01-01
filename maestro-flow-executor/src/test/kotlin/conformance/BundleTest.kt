package maestro.flowexecutor.conformance

import com.google.common.truth.Truth.assertThat
import maestro.utils.artifacts.ArtifactEntry
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind
import maestro.utils.artifacts.ArtifactManifest
import maestro.utils.artifacts.ArtifactManifestWriter
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class BundleTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `a manifest file with no entries reads as an empty manifest`() {
        Files.writeString(dir.resolve("manifest.json"), """{ "${'$'}schema" : "https://example.com/v1.schema.json" }""")

        assertThat(Bundle.readManifest(dir)).isEqualTo(ArtifactManifest())
    }

    @Test
    fun `what the shared writer writes for an empty manifest reads back equal`() {
        ArtifactManifestWriter.write(dir, ArtifactManifest())

        assertThat(Bundle.readManifest(dir)).isEqualTo(ArtifactManifest())
    }

    @Test
    fun `what the shared writer writes reads back equal`() {
        val manifest = ArtifactManifest(
            listOf(
                ArtifactEntry(ArtifactKind.SCREENSHOT, ArtifactFormat.PNG, "screenshots", count = 1),
                ArtifactEntry(ArtifactKind.MAESTRO_LOG, ArtifactFormat.TXT, "logs/maestro.log", sizeBytes = 3),
                ArtifactEntry(ArtifactKind.DEVICE_LOG, format = null, "logs/device.log", sizeBytes = 0, metadata = mapOf("source" to "emulator")),
            ),
        )
        ArtifactManifestWriter.write(dir, manifest)

        assertThat(Bundle.readManifest(dir)).isEqualTo(manifest)
    }

    @Test
    fun `a folder entry lists every file under it, however deep`() {
        write("takeScreenshot/home.png")
        write("takeScreenshot/login/form.png")
        write("logs/maestro.log")
        val manifest = ArtifactManifest(
            listOf(
                ArtifactEntry(ArtifactKind.TAKE_SCREENSHOT, ArtifactFormat.PNG, "takeScreenshot", count = 2),
                ArtifactEntry(ArtifactKind.CRASH_REPORT, ArtifactFormat.TXT, "logs/crash.txt"),
            ),
        )

        assertThat(Bundle.listedFiles(dir, manifest))
            .containsExactly("takeScreenshot/home.png", "takeScreenshot/login/form.png", "logs/crash.txt")
        assertThat(Bundle.filesIn(dir))
            .containsExactly("takeScreenshot/home.png", "takeScreenshot/login/form.png", "logs/maestro.log")
    }

    @Test
    fun `a folder entry whose folder does not exist lists nothing`() {
        val manifest =
            ArtifactManifest(listOf(ArtifactEntry(ArtifactKind.SCREENSHOT, ArtifactFormat.PNG, "screenshots", count = 1)))

        assertThat(Bundle.listedFiles(dir, manifest)).isEmpty()
    }

    @Test
    fun `a snapshot changes when a byte changes or an empty directory appears`() {
        write("flow.yaml")
        val before = Bundle.snapshot(dir)

        assertThat(Bundle.snapshot(dir)).isEqualTo(before)
        Files.createDirectories(dir.resolve("empty"))
        assertThat(Bundle.snapshot(dir)).isNotEqualTo(before)
        Files.delete(dir.resolve("empty"))
        Files.writeString(dir.resolve("flow.yaml"), "flow.yaml\n")
        assertThat(Bundle.snapshot(dir)).isNotEqualTo(before)
        // The same size, other bytes.
        Files.writeString(dir.resolve("flow.yaml"), "flow.yamm")
        assertThat(Bundle.snapshot(dir)).isNotEqualTo(before)
        assertThat(before).containsExactly("flow.yaml", "file, 9 bytes, sha256 ee5fcbb6115b46f7")
    }

    @Test
    fun `a path leaves its folder when it is absolute or climbs`() {
        assertThat(Bundle.leavesItsFolder("logs/maestro.log")).isFalse()
        assertThat(Bundle.leavesItsFolder("logs/..hidden/a..b.txt")).isFalse()
        assertThat(Bundle.leavesItsFolder("/tmp/maestro.log")).isTrue()
        assertThat(Bundle.leavesItsFolder("../maestro.log")).isTrue()
        assertThat(Bundle.leavesItsFolder("logs/../../maestro.log")).isTrue()
        assertThat(Bundle.leavesItsFolder("logs\\..\\maestro.log")).isTrue()
    }

    @Test
    fun `a link to somewhere else leaves the folder, and a link inside it does not`(@TempDir elsewhere: Path) {
        write("logs/maestro.log")
        Files.writeString(elsewhere.resolve("target.txt"), "target")
        Files.createSymbolicLink(dir.resolve("inside.log"), dir.resolve("logs/maestro.log"))
        assertThat(Bundle.pathsThatLeave(dir)).isEmpty()

        Files.createSymbolicLink(dir.resolve("logs/file.txt"), elsewhere.resolve("target.txt"))
        Files.createSymbolicLink(dir.resolve("folder"), elsewhere)
        Files.createSymbolicLink(dir.resolve("nowhere"), elsewhere.resolve("missing"))
        assertThat(Bundle.pathsThatLeave(dir)).containsExactly("logs/file.txt", "folder", "nowhere")
    }

    @Test
    fun `a file is listed by its own entry or by the folder it is under`() {
        val screenshots = ArtifactEntry(ArtifactKind.SCREENSHOT, ArtifactFormat.PNG, "screenshots", count = 1)
        val log = ArtifactEntry(ArtifactKind.MAESTRO_LOG, ArtifactFormat.TXT, "logs/maestro.log")
        val manifest = ArtifactManifest(listOf(screenshots, log))

        assertThat(Bundle.entryListing(manifest, "screenshots/step-001.png")).isEqualTo(screenshots)
        assertThat(Bundle.entryListing(manifest, "logs/maestro.log")).isEqualTo(log)
        assertThat(Bundle.entryListing(manifest, "screenshots")).isNull()
        assertThat(Bundle.entryListing(manifest, "screenshots-2/a.png")).isNull()
    }

    private fun write(relativePath: String) {
        val file = dir.resolve(relativePath)
        Files.createDirectories(file.parent)
        Files.writeString(file, relativePath)
    }
}
