package maestro.android

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.ThrowingSupplier
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.Collections
import kotlin.concurrent.thread

/**
 * With no device listed by an adb server, discovery probes every emulator port (5555 to 5683) on
 * the host. Any other program listening on one of them must be skipped, not wait for an adb reply
 * that never comes.
 */
class AndroidDeviceDiscoveryTest {

    @Test
    fun `a program on an emulator port that never answers does not block listing devices`() {
        val loopback = InetAddress.getLoopbackAddress()
        val silentServer = (5555..5683).firstNotNullOfOrNull { port ->
            try {
                ServerSocket(port, 50, loopback)
            } catch (e: IOException) {
                null
            }
        }
        assumeTrue(silentServer != null, "every port from 5555 to 5683 is taken on this machine")
        silentServer!!

        // Accepts every connection and never writes a byte, like a local HTTP server would.
        val accepted = Collections.synchronizedList(mutableListOf<Socket>())
        thread(isDaemon = true) {
            while (!silentServer.isClosed) {
                try {
                    accepted += silentServer.accept()
                } catch (e: IOException) {
                    break
                }
            }
        }

        try {
            val devices = assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                ThrowingSupplier { AndroidDeviceConnection.list(host = loopback.hostAddress) },
            )
            devices.forEach { it.close() }

            assertThat(devices.map { it.serial }).doesNotContain("${loopback.hostAddress}:${silentServer.localPort}")
        } finally {
            silentServer.close()
            synchronized(accepted) { accepted.forEach { it.close() } }
        }
    }
}
