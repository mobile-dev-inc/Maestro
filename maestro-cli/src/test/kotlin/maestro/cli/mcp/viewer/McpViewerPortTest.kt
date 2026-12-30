package maestro.cli.mcp.viewer

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class McpViewerPortTest {

    private fun bindLocal(port: Int): ServerSocket =
        ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", port)) }

    private fun freeRange(size: Int): IntRange {
        val base = ServerSocket(0).use { it.localPort }.coerceAtMost(65535 - size)
        return base until base + size
    }

    @Test
    fun `skips a port that is already taken`() {
        val range = freeRange(5)
        bindLocal(range.first).use {
            val (socket, port) = bindFirstAvailable(null, range, ::bindLocal)
            socket.use { assertThat(port).isNotEqualTo(range.first) }
        }
    }

    @Test
    fun `moves on when the port is taken between the check and the bind`() {
        val range = freeRange(5)
        val attempts = mutableListOf<Int>()
        val (result, port) = bindFirstAvailable(null, range) { candidate ->
            attempts += candidate
            if (attempts.size == 1) throw IOException("bind failed", BindException("Address already in use"))
            candidate
        }
        assertThat(attempts).hasSize(2)
        assertThat(port).isEqualTo(attempts[1])
        assertThat(result).isEqualTo(attempts[1])
    }

    @Test
    fun `servers started at the same moment get different ports`() {
        val range = freeRange(20)
        val callers = 8
        val ready = CountDownLatch(callers)
        val executor = Executors.newFixedThreadPool(callers)
        try {
            val sockets = executor.invokeAll(List(callers) {
                Callable {
                    ready.countDown()
                    ready.await()
                    bindFirstAvailable(null, range, ::bindLocal)
                }
            }).map { it.get() }
            try {
                val ports = sockets.map { it.second }
                assertThat(ports.toSet()).hasSize(callers)
            } finally {
                sockets.forEach { it.first.close() }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `other errors are not swallowed`() {
        val range = freeRange(5)
        val error = assertThrows<IllegalStateException> {
            bindFirstAvailable(null, range) { throw IllegalStateException("boom") }
        }
        assertThat(error).hasMessageThat().isEqualTo("boom")
    }

    @Test
    fun `a requested port that is taken fails instead of falling back`() {
        val range = freeRange(5)
        bindLocal(range.first).use {
            assertThrows<BindException> { bindFirstAvailable(range.first, range, ::bindLocal) }
        }
    }

    @Test
    fun `fails clearly when every port is taken`() {
        val range = freeRange(2)
        bindLocal(range.first).use {
            bindLocal(range.last).use {
                val error = assertThrows<BindException> { bindFirstAvailable(null, range, ::bindLocal) }
                assertThat(error).hasMessageThat().contains("No free port")
            }
        }
    }
}
