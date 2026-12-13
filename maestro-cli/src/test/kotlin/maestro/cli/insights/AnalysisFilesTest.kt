package maestro.cli.insights

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

class AnalysisFilesTest {

    @TempDir
    lateinit var dir: Path

    private fun screenshot(path: String, color: Color) {
        val file = dir.resolve(path)
        Files.createDirectories(file.parent)
        val image = BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply { this.color = color; fillRect(0, 0, 40, 40); dispose() }
        ImageIO.write(image, "png", file.toFile())
    }

    @Test
    fun `a run's screenshots, commands and logs are what an analysis reads`() {
        screenshot("Sign in/screenshots/step-001.png", Color.WHITE)
        screenshot("Sign in/screenshots/step-002.png", Color.BLACK)
        Files.writeString(dir.resolve("Sign in/commands.json"), "[]")
        Files.writeString(dir.resolve("Sign in/manifest.json"), "{}")
        Files.createDirectories(dir.resolve("Sign in/logs"))
        Files.writeString(dir.resolve("Sign in/logs/maestro.log"), "a flow's log")
        Files.writeString(dir.resolve("maestro.log"), "the run's log")

        val files = AnalysisFiles.of(dir)!!

        assertThat(files.screenshots.map { dir.relativize(it.path).toString() })
            .containsExactly("Sign in/screenshots/step-001.png", "Sign in/screenshots/step-002.png")
        assertThat(files.commands.map { String(it.data) }).containsExactly("[]")
        assertThat(files.logs.map { String(it.data) }).containsExactly("a flow's log", "the run's log")
    }

    @Test
    fun `a screenshot that looks like one already kept is left out`() {
        screenshot("a/1.png", Color.WHITE)
        screenshot("a/2.png", Color.WHITE)
        screenshot("a/3.png", Color.BLACK)
        screenshot("a/4.png", Color.BLACK)

        assertThat(AnalysisFiles.of(dir)!!.screenshots).hasSize(2)
    }

    @Test
    fun `a run that left no file has nothing to analyse`() {
        assertThat(AnalysisFiles.of(dir)).isNull()
    }
}
