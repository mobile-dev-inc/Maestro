package maestro.cli.mcp.tools

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class TakeScreenshotToolTest {

    private fun png(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", out)
        return out.toByteArray()
    }

    private fun jpegSize(png: ByteArray): Pair<Int, Int> {
        val jpeg = TakeScreenshotTool.toJpeg(png)
        // A JPEG starts with FF D8.
        assertThat(jpeg[0]).isEqualTo(0xFF.toByte())
        assertThat(jpeg[1]).isEqualTo(0xD8.toByte())
        val image = ImageIO.read(ByteArrayInputStream(jpeg))
        return image.width to image.height
    }

    @Test
    fun `a screenshot larger than a vision model takes is scaled down to fit`() {
        assertThat(jpegSize(png(3000, 1500))).isEqualTo(2000 to 1000)
        assertThat(jpegSize(png(1200, 2400))).isEqualTo(1000 to 2000)
    }

    @Test
    fun `a screenshot that fits keeps its size`() {
        assertThat(jpegSize(png(1080, 1920))).isEqualTo(1080 to 1920)
    }
}
