package maestro.flowexecutor.maestro2

import com.google.common.truth.Truth.assertThat
import maestro.utils.artifacts.ArtifactKind
import maestro.utils.artifacts.BundleLayout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The manifest the executor writes itself, when `Orchestra` wrote none: one entry it cannot list does not lose the others. */
class ArtifactBundleTest {

    @TempDir
    lateinit var dir: Path

    private fun write(outputDir: Path, relativePath: String) {
        val file = outputDir.resolve(relativePath)
        Files.createDirectories(file.parent)
        Files.writeString(file, "content")
    }

    @Test
    fun `an entry that points at nothing is left out, and the files beside it are still listed`() {
        val outputDir = Files.createDirectories(dir.resolve("out"))
        write(outputDir, BundleLayout.COMMANDS_JSON)
        write(outputDir, "${BundleLayout.STEP_SCREENSHOTS_DIR}/step-001-back.png")
        Files.createSymbolicLink(outputDir.resolve("${BundleLayout.STEP_SCREENSHOTS_DIR}/gone.png"), dir.resolve("deleted.png"))

        val bundle = ArtifactBundle(outputDir)
        val manifest = bundle.manifest()

        assertThat(Files.isRegularFile(outputDir.resolve(BundleLayout.MANIFEST_JSON))).isTrue()
        assertThat(manifest.entries.map { it.kind }).containsExactly(ArtifactKind.COMMAND_METADATA, ArtifactKind.SCREENSHOT)
        assertThat(manifest.entries.single { it.kind == ArtifactKind.SCREENSHOT }.count).isEqualTo(1)
        assertThat(bundle.listedFiles(manifest).map { it.first })
            .containsExactly(BundleLayout.COMMANDS_JSON, "${BundleLayout.STEP_SCREENSHOTS_DIR}/step-001-back.png")
    }
}
