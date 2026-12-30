package maestro.ai.cloud

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit

class ApiClientProxyTest {

    @Test
    fun `routes requests through default ProxySelector`() = runBlocking {
        val targetHost = "copilot.invalid"
        val proxyServer = MockWebServer()
        proxyServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"text":"extracted via proxy"}""")
        )
        proxyServer.start()

        val previousSelector = ProxySelector.getDefault()
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(proxyServer.hostName, proxyServer.port))
        ProxySelector.setDefault(
            object : ProxySelector() {
                override fun select(uri: URI?): List<Proxy> =
                    if (uri?.host == targetHost) {
                        listOf(proxy)
                    } else {
                        previousSelector?.select(uri) ?: listOf(Proxy.NO_PROXY)
                    }

                override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
                    previousSelector?.connectFailed(uri, sa, ioe)
                }
            }
        )

        val apiClient = ApiClient(baseUrl = "http://$targetHost")
        try {
            val response = apiClient.extractTextWithAi(
                apiKey = "test-api-key",
                query = "Extract text",
                screen = byteArrayOf(1, 2, 3),
            )

            assertThat(response.text).isEqualTo("extracted via proxy")

            val recordedRequest = proxyServer.takeRequest(5, TimeUnit.SECONDS)
            assertThat(recordedRequest).isNotNull()
            assertThat(recordedRequest!!.method).isEqualTo("POST")
            assertThat(recordedRequest.requestLine).contains("http://$targetHost/v2/extract-text")
            assertThat(recordedRequest.getHeader("Authorization")).isEqualTo("Bearer test-api-key")
        } finally {
            apiClient.httpClient.close()
            ProxySelector.setDefault(previousSelector)
            proxyServer.shutdown()
        }
    }
}
