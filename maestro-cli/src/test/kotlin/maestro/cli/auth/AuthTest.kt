package maestro.cli.auth

import com.google.common.truth.Truth.assertThat
import maestro.cli.api.ApiClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetAddress
import java.net.URI
import kotlin.concurrent.thread

/** Signs in with a browser and a Maestro Cloud of the test's own. The token is kept by the test, and nowhere else. */
class AuthTest {

    private val cloud = MockWebServer()
    private val kept = mutableListOf<String>()

    @BeforeEach
    fun startCloud() {
        cloud.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @AfterEach
    fun stopCloud() {
        cloud.shutdown()
    }

    @Test
    fun `signing in keeps the token that the browser's code is exchanged for`() {
        cloud.enqueue(MockResponse().setBody("the-token"))
        // What the page does once the user has signed in: it sends the browser back to this machine, with a code.
        val browser = { url: String ->
            assertThat(url).startsWith("${cloudUrl()}/v2/maestroLogin/authUrl?port=")
            thread { URI("http://127.0.0.1:${url.substringAfter("port=")}/callback?code=the-code").toURL().readText() }
            true
        }

        val token = Auth(ApiClient(cloudUrl()), openBrowser = browser, keepToken = { kept += it }).triggerSignInFlow()

        assertThat(token).isEqualTo("the-token")
        assertThat(kept).containsExactly("the-token")
        val exchange = cloud.takeRequest()
        assertThat(exchange.path).isEqualTo("/v2/maestroLogin/exchange")
        assertThat(exchange.body.readUtf8()).isEqualTo("the-code")
    }

    @Test
    fun `without a browser to open, signing in fails and keeps nothing`() {
        val auth = Auth(ApiClient(cloudUrl()), openBrowser = { false }, keepToken = { kept += it })

        assertThrows<UnsupportedOperationException> { auth.triggerSignInFlow() }

        assertThat(kept).isEmpty()
        assertThat(cloud.requestCount).isEqualTo(0)
    }

    private fun cloudUrl() = "http://127.0.0.1:${cloud.port}"
}
