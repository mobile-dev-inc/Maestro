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
    }

    private fun write(relativePath: String) {
        val file = dir.resolve(relativePath)
        Files.createDirectories(file.parent)
        Files.writeString(file, relativePath)
    }
}
