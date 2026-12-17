package maestro.cli.auth

import com.google.common.truth.Truth.assertThat
import io.ktor.server.application.ApplicationCall
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.response.respondText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI

class AuthCallbackServerTest {

    private var server: ApplicationEngine? = null

    @AfterEach
    fun tearDown() {
        server?.stop(0, 0)
    }

    @Test
    fun `callback server listens on loopback only`() {
        server = Auth.startCallbackServer(port = 0) {}

        val hosts = runBlocking { server!!.resolvedConnectors() }.map { it.host }
        assertThat(hosts).containsExactly("127.0.0.1")
    }

    @Test
    fun `callback is reachable on loopback`() {
        val received = CompletableDeferred<String?>()
        server = Auth.startCallbackServer(port = 0) { call: ApplicationCall ->
            received.complete(call.request.queryParameters["code"])
            call.respondText("ok")
        }
        val port = boundPort()

        val connection = URI("http://127.0.0.1:$port/callback?code=abc").toURL().openConnection().apply {
            connectTimeout = 5_000
            readTimeout = 5_000
        }
        val body = connection.getInputStream().bufferedReader().use { it.readText() }

        assertThat(body).isEqualTo("ok")
        assertThat(runBlocking { withTimeout(5_000) { received.await() } }).isEqualTo("abc")
    }

    @Test
    fun `callback is not reachable on other interfaces`() {
        val lanAddress = nonLoopbackIPv4Address()
        assumeTrue(lanAddress != null, "No non-loopback IPv4 interface on this machine")

        server = Auth.startCallbackServer(port = 0) {}
        val port = boundPort()

        val refused = try {
            Socket().use { it.connect(InetSocketAddress(lanAddress, port), 2_000) }
            false
        } catch (e: ConnectException) {
            true
        } catch (e: SocketTimeoutException) {
            // A firewall that drops the connection also means the server isn't reachable there.
            true
        }
        assertThat(refused).isTrue()
    }

    private fun boundPort(): Int = runBlocking { server!!.resolvedConnectors() }.single().port

    private fun nonLoopbackIPv4Address(): InetAddress? =
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
}
