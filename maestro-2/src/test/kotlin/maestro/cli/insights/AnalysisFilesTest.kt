package maestro.cli.insights

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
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

    private val listing get() = dir.resolve("listing.json")

    @AfterEach
    fun forgetListing() {
        System.clearProperty(AnalysisFiles.LISTING)
    }

    private fun askedFor() {
        Files.createFile(listing)
        System.setProperty(AnalysisFiles.LISTING, listing.toString())
    }

    private fun screenshot(name: String, color: Color): Path {
        val image = BufferedImage(40, 80, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply { this.color = color; fillRect(0, 0, 40, 80); dispose() }
        return dir.resolve("run").resolve(name).also { ImageIO.write(image, "png", it.toFile()) }
    }

    private fun JsonObject.paths(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun `lists a run's screenshots, less those that look like one kept, its commands and its log`() {
        val output = Files.createDirectories(dir.resolve("run"))
        val red = screenshot("screenshot-1.png", Color.RED)
        val redAgain = screenshot("screenshot-2.png", Color.RED)
        val blue = screenshot("screenshot-3.png", Color.BLUE)
        val commands = Files.writeString(output.resolve("commands-(flow.yaml).json"), "[]")
        val log = Files.writeString(output.resolve("maestro.log"), "a log")
        Files.writeString(output.resolve("notes.txt"), "not for an analysis")
        askedFor()

        AnalysisFiles.list(output)

        val listed = Json.parseToJsonElement(Files.readString(listing)).jsonObject
        assertThat(listed.getValue("dir").jsonPrimitive.content).isEqualTo(output.toAbsolutePath().toString())
        val screenshots = listed.paths("screenshots")
        assertThat(screenshots).hasSize(2)
        assertThat(screenshots).contains(blue.toString())
        assertThat(screenshots).containsAnyOf(red.toString(), redAgain.toString())
        assertThat(listed.paths("commands")).containsExactly(commands.toString())
        assertThat(listed.paths("logs")).containsExactly(log.toString())
    }

    @Test
    fun `lists nothing for a run that left nothing behind`() {
        val output = Files.createDirectories(dir.resolve("run"))
        askedFor()

        AnalysisFiles.list(output)

        assertThat(Files.size(listing)).isEqualTo(0)
    }

    @Test
    fun `lists nothing unless it was asked for`() {
        val output = Files.createDirectories(dir.resolve("run"))
        Files.writeString(output.resolve("maestro.log"), "a log")

        AnalysisFiles.list(output)

        assertThat(Files.list(dir).use { it.count() }).isEqualTo(1)
    }
}
