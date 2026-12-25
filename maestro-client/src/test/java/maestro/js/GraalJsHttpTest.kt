package maestro.js

import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.graalvm.polyglot.proxy.ProxyObject
import org.junit.jupiter.api.Test

class GraalJsHttpTest {

    @Test
    fun `an empty 204 that declares gzip has an empty body`() {
        assertEmptyBody(status = 204)
    }

    @Test
    fun `an empty error reply that declares gzip has an empty body`() {
        assertEmptyBody(status = 500)
    }

    private fun assertEmptyBody(status: Int) {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(status)
                    .setHeader("Content-Encoding", "gzip")
                    .setHeader("Content-Length", "0")
            )

            val response = GraalJsHttp(OkHttpClient()).delete(server.url("/stops/1").toString()) as ProxyObject

            assertThat(response.getMember("status")).isEqualTo(status)
            assertThat(response.getMember("body")).isEqualTo("")
        }
    }
}
