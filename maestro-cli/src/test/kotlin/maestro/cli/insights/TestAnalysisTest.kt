package maestro.cli.insights

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.google.common.truth.Truth.assertThat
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
    fun `a run that left nothing to analyse is not sent`() {
        val said = printed { analysis().analyze(Files.createDirectories(dir.resolve("run"))) }

        assertThat(said).contains("No screenshots or debug artifacts found for analysis.")
        assertThat(cloud.requestCount).isEqualTo(0)
    }

    @Test
    fun `sends the files the run left, and puts the report with them`() {
        val output = Files.createDirectories(dir.resolve("run"))
        Files.writeString(Files.createDirectories(output.resolve("A flow")).resolve("commands.json"), "[]")
        Files.writeString(output.resolve("maestro.log"), "a log")
        cloud.enqueue(
            MockResponse().setBody("""{"htmlReport": "<html>the report</html>", "output": "The analysis is at {{outputFilePath}}", "insights": []}""")
        )

        val said = printed { analysis().analyze(output) }

        val request = cloud.takeRequest()
        assertThat(request.path).isEqualTo("/v2/analyze")
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer the-key")
        val sent: Map<String, List<Map<String, Any?>>> = jacksonObjectMapper().readValue(request.body.readUtf8())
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
        Files.writeString(output.resolve("maestro.log"), "a log")
        cloud.enqueue(MockResponse().setResponseCode(500).setBody("no analysis today"))

        val said = printed { analysis().analyze(output) }

        assertThat(said).contains("Unexpected error while analyzing Flow(s): Analyze request failed (500): no analysis today")
    }
}
