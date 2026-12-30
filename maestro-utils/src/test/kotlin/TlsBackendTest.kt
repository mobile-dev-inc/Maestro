import com.google.common.truth.Truth.assertThat
import maestro.utils.HttpClient
import maestro.utils.TlsBackend
import maestro.utils.TlsBackend.Outcome
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.bouncycastle.jsse.BCSSLSocket
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.security.Security
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Talks to a local TLS 1.3 server that accepts only [TlsBackend.HYBRID_GROUP] as its key exchange,
 * so a handshake can only complete if the client offered the post-quantum hybrid group.
 */
class TlsBackendTest {

    @Test
    fun `OkHttp clients complete a handshake that requires the hybrid group`() {
        val client = HttpClient.build("TlsBackendTest").newBuilder()
            .sslSocketFactory(clientTrust.sslSocketFactory(), clientTrust.trustManager)
            .build()

        val response = client.newCall(Request.Builder().url(server.url).build()).execute()

        assertThat(response.body?.string()).isEqualTo("ok")
    }

    @Test
    fun `without it, the JDK's own TLS cannot complete that handshake`() {
        // Proves the server really refuses classical key exchange, which is what makes the test above mean something.
        assumeFalse(TlsBackend.jvmOffersHybridGroup(), "this JVM's TLS offers the hybrid group itself")
        val jdkContext = SSLContext.getInstance("TLS", "SunJSSE").apply {
            init(null, arrayOf(clientTrust.trustManager), null)
        }

        assertThrows<SSLHandshakeException> {
            (jdkContext.socketFactory.createSocket(server.address, server.port) as SSLSocket).use { it.startHandshake() }
        }
    }

    @Test
    fun `a connection dropped partway through the TLS handshake is recorded, refused or untrusted ones are not`() {
        val client = HttpClient.build("TlsBackendTest")

        // Nothing listening: fails before TLS starts, as when offline, so it says nothing about TLS.
        val unusedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertThrows<IOException> {
            client.newCall(Request.Builder().url("https://127.0.0.1:$unusedPort/").build()).execute()
        }
        assertThat(TlsBackend.handshakeFailed).isFalse()

        // The default trust store doesn't trust the test server: Java's own TLS would refuse it too.
        assertThrows<IOException> {
            client.newCall(Request.Builder().url(server.url).build()).execute()
        }
        assertThat(TlsBackend.handshakeFailed).isFalse()

        // What a proxy that chokes on the ClientHello looks like: reads it, then hangs up.
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { dropper ->
            thread(isDaemon = true) {
                runCatching { dropper.accept().use { it.getInputStream().read(ByteArray(512)) } }
            }
            assertThrows<IOException> {
                client.newCall(Request.Builder().url("https://127.0.0.1:${dropper.localPort}/").build()).execute()
            }
        }
        assertThat(TlsBackend.handshakeFailed).isTrue()
    }

    @Test
    fun `install leaves the JDK's providers ahead of Bouncy Castle`() {
        assertThat(Security.getProviders().first().name).isNotEqualTo("BC")
    }

    @Test
    fun `MAESTRO_USE_JAVA_TLS accepts the usual truthy values and nothing else`() {
        listOf("1", "true", "TRUE", "yes").forEach { assertThat(TlsBackend.isSet(it)).isTrue() }
        listOf(null, "", " ", "0", "false", "no").forEach { assertThat(TlsBackend.isSet(it)).isFalse() }
    }

    @Test
    fun `MAESTRO_USE_JAVA_TLS gives up post-quantum key exchange only where Java's TLS lacks it`() {
        val noBouncyCastle = { error("must not switch to Bouncy Castle") }

        assertThat(TlsBackend.decide("true", jvmOffersHybridGroup = { false }, routeThroughBouncyCastle = noBouncyCastle))
            .isEqualTo(Outcome.JAVA_TLS_WITHOUT_PQC)
        // Java's TLS already has the group, so the variable costs nothing and there's nothing to warn about.
        assertThat(TlsBackend.decide("true", jvmOffersHybridGroup = { true }, routeThroughBouncyCastle = noBouncyCastle))
            .isEqualTo(Outcome.JVM_NATIVE)
    }

    @Test
    fun `without MAESTRO_USE_JAVA_TLS, Bouncy Castle is used only where Java's TLS lacks the group`() {
        assertThat(TlsBackend.decide(null, jvmOffersHybridGroup = { true }, routeThroughBouncyCastle = { error("not needed") }))
            .isEqualTo(Outcome.JVM_NATIVE)
        assertThat(TlsBackend.decide(null, jvmOffersHybridGroup = { false }, routeThroughBouncyCastle = { Outcome.BOUNCY_CASTLE }))
            .isEqualTo(Outcome.BOUNCY_CASTLE)
    }

    private class HybridOnlyServer : AutoCloseable {
        val address: InetAddress = InetAddress.getLoopbackAddress()
        private val certificate = HeldCertificate.Builder().addSubjectAlternativeName(address.hostAddress).build()
        val trustedCertificate = certificate.certificate
        private val serverSocket: SSLServerSocket
        val port: Int get() = serverSocket.localPort
        val url: String get() = "https://${address.hostAddress}:$port/"

        init {
            // BCJSSE's own key manager: as a server it selects no credentials from the JDK's.
            val provider = BouncyCastleJsseProvider()
            val password = CharArray(0)
            val keyStore = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry("server", certificate.keyPair.private, password, arrayOf(certificate.certificate))
            }
            val keyManagers = KeyManagerFactory.getInstance("PKIX", provider).apply { init(keyStore, password) }.keyManagers
            val context = SSLContext.getInstance("TLS", provider).apply { init(keyManagers, null, null) }
            serverSocket = context.serverSocketFactory.createServerSocket(0, 8, address) as SSLServerSocket
            thread(isDaemon = true, name = "hybrid-only-tls-server") { serve() }
        }

        private fun serve() {
            while (!serverSocket.isClosed) {
                val socket = try { serverSocket.accept() } catch (e: Exception) { return }
                thread(isDaemon = true) {
                    socket.use {
                        val bcSocket = it as BCSSLSocket
                        bcSocket.parameters = bcSocket.parameters.apply {
                            protocols = arrayOf("TLSv1.3")
                            namedGroups = arrayOf(TlsBackend.HYBRID_GROUP)
                        }
                        try {
                            val reader = it.getInputStream().bufferedReader()
                            while (reader.readLine()?.isNotEmpty() == true) Unit
                            it.getOutputStream().write(
                                "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray()
                            )
                            it.getOutputStream().flush()
                        } catch (e: Exception) {
                            // A client that can't agree a key exchange fails here; that's the point.
                        }
                    }
                }
            }
        }

        override fun close() = serverSocket.close()
    }

    companion object {
        private lateinit var outcome: Outcome
        private lateinit var server: HybridOnlyServer
        private lateinit var clientTrust: HandshakeCertificates

        @BeforeAll
        @JvmStatic
        fun setUp() {
            // Before anything in this JVM touches OkHttp (okhttp-tls below does).
            outcome = TlsBackend.install()
            assertThat(outcome).isAnyOf(Outcome.BOUNCY_CASTLE, Outcome.JVM_NATIVE)
            server = HybridOnlyServer()
            clientTrust = HandshakeCertificates.Builder().addTrustedCertificate(server.trustedCertificate).build()
        }

        @AfterAll
        @JvmStatic
        fun tearDown() = server.close()
    }
}
