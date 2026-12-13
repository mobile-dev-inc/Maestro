package maestro.cli.insights

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import maestro.cli.api.ApiClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Base64

class TestAnalysisTest {

    @TempDir
    lateinit var dir: Path

    private val cloud = MockWebServer()

    @BeforeEach
    fun start() {
        cloud.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @AfterEach
    fun stop() {
        cloud.shutdown()
    }

    // With a key, nobody is asked to sign in.
    private fun analysis() = TestAnalysis(ApiClient("http://127.0.0.1:${cloud.port}"), apiKey = "the-key")

    private fun TestAnalysis.listing(): Path = Paths.get(engineProperties.getValue("maestro.analysisFiles"))

    /** What [block] prints. */
    private fun printed(block: () -> Unit): String {
        val out = System.out
        val captured = ByteArrayOutputStream()
        System.setOut(PrintStream(captured, true))
        try {
            block()
        } finally {
            System.setOut(out)
        }
        return captured.toString()
    }

    @Test
    fun `names a file to the engine, which is gone once the analysis is closed`() {
        val analysis = analysis()
        val listing = analysis.listing()

        assertThat(Files.size(listing)).isEqualTo(0)
        analysis.close()
        assertThat(Files.exists(listing)).isFalse()
    }

    @Test
    fun `a run that listed nothing is not analysed`() {
        val said = printed { analysis().use { it.analyze() } }

        assertThat(said).isEmpty()
        assertThat(cloud.requestCount).isEqualTo(0)
    }

    @Test
    fun `sends the files the engine listed, and puts the report with the run's output`() {
        val output = Files.createDirectories(dir.resolve("run"))
        val screenshot = Files.write(output.resolve("screenshot.png"), byteArrayOf(1, 2, 3))
        val commands = Files.writeString(output.resolve("commands.json"), "[]")
        val log = Files.writeString(output.resolve("maestro.log"), "a log")
        cloud.enqueue(
            MockResponse().setBody("""{"htmlReport": "<html>the report</html>", "output": "The analysis is at {{outputFilePath}}", "insights": []}""")
        )

        val said = printed {
            analysis().use { analysis ->
                Files.writeString(
                    analysis.listing(),
                    buildJsonObject {
                        put("dir", output.toString())
                        putJsonArray("screenshots") { add(screenshot.toString()) }
                        putJsonArray("commands") { add(commands.toString()) }
                        putJsonArray("logs") { add(log.toString()) }
                    }.toString(),
                )
                analysis.analyze()
            }
        }

        val request = cloud.takeRequest()
        assertThat(request.path).isEqualTo("/v2/analyze")
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer the-key")
        val sent: Map<String, List<Map<String, Any?>>> = jacksonObjectMapper().readValue(request.body.readUtf8())
        assertThat(sent.getValue("screenshots").single()["data"]).isEqualTo(Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3)))
        assertThat(sent.getValue("commands").single()["data"]).isEqualTo(Base64.getEncoder().encodeToString("[]".toByteArray()))
        assertThat(sent.getValue("logs").single()["data"]).isEqualTo(Base64.getEncoder().encodeToString("a log".toByteArray()))

        val report = output.resolve("insights-report.html")
        assertThat(Files.readString(report)).isEqualTo("<html>the report</html>")
        assertThat(said).contains("Analyzing Flow(s)...")
        assertThat(said).contains("The analysis is at file:")
        assertThat(said).contains(report.toString())
    }

    @Test
    fun `an analysis the cloud turns down is said, and does not fail the run`() {
        val output = Files.createDirectories(dir.resolve("run"))
        cloud.enqueue(MockResponse().setResponseCode(500).setBody("no analysis today"))

        val said = printed {
            analysis().use { analysis ->
                Files.writeString(analysis.listing(), buildJsonObject { put("dir", output.toString()) }.toString())
                analysis.analyze()
            }
        }

        assertThat(said).contains("Unexpected error while analyzing Flow(s): Analyze request failed (500): no analysis today")
    }
}
