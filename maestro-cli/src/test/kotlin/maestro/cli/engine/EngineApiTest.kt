package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Talks to an engine's API as the client does, with [FakeEngineApi] running as the engine process. */
class EngineApiTest {

    @TempDir
    lateinit var dir: Path

    private val requests get() = dir.resolve("requests.txt")
    private val stopped get() = dir.resolve("stopped.txt")
    private val release get() = dir.resolve("release.txt")

    private val engines = CopyOnWriteArrayList<Process>()
    private val api = EngineApi(::startFakeEngine)

    private fun startFakeEngine(): Process {
        val java = Paths.get(System.getProperty("java.home"), "bin", "java").toString()
        val builder = ProcessBuilder(java, "-classpath", System.getProperty("java.class.path"), FakeEngineApi::class.java.name)
            .redirectError(ProcessBuilder.Redirect.INHERIT)
        builder.environment().apply {
            put("FAKE_ENGINE_REQUESTS", requests.toString())
            put("FAKE_ENGINE_STOPPED", stopped.toString())
            put("FAKE_ENGINE_RELEASE", release.toString())
        }
        return builder.start().also { engines += it }
    }

    @AfterEach
    fun close() {
        api.close()
        engines.forEach { it.destroyForcibly() }
    }

    @Test
    fun `a call is answered with the engine's result`() {
        val result = api.call("hierarchy", buildJsonObject { put("device", "fake-1") })

        assertThat(result.toString()).isEqualTo("""{"hierarchy":"{\"elements\":[]}"}""")
        assertThat(Files.readString(requests).trim())
            .isEqualTo("""{"id":1,"method":"hierarchy","params":{"device":"fake-1"}}""")
    }

    @Test
    fun `an error from the engine is thrown with the engine's message`() {
        val failure = assertThrows<EngineApiException> {
            api.call("hierarchy", buildJsonObject { put("device", "missing") })
        }

        assertThat(failure.message).isEqualTo("Failed to inspect screen: Device with id missing is not connected")
    }

    @Test
    fun `the engine is started by the first call and kept for the next`() {
        api.call("devices")
        api.call("devices")

        assertThat(engines).hasSize(1)
    }

    @Test
    fun `events arrive in order, ahead of the answer to the request that caused them`() {
        val events = CopyOnWriteArrayList<JsonObject>()
        api.onEvent("viewer") { events += it }
        api.onEvent("other") { error("not an event of this name") }

        api.call("run", buildJsonObject { put("device", "fake-1") })

        assertThat(events.map { it.getValue("type").toString() }).containsExactly("\"maestro.flow_state\"")
    }

    @Test
    fun `a call that takes long does not hold up another`() {
        val slow = thread { api.call("slow") }
        waitUntil { Files.exists(requests) && Files.readString(requests).contains("slow") }

        api.call("devices")

        assertThat(slow.isAlive).isTrue()
        Files.writeString(release, "go")
        slow.join(TimeUnit.SECONDS.toMillis(30))
        assertThat(slow.isAlive).isFalse()
    }

    @Test
    fun `when the engine dies the call it had fails, and the next call starts a new engine`() {
        val failure = assertThrows<EngineApiException> { api.call("exit") }
        assertThat(failure.message).contains("stopped before it answered")

        assertThat(api.call("devices").toString()).contains("fake-1")
        assertThat(engines).hasSize(2)
    }

    @Test
    fun `an engine that cannot be started is reported to the caller`() {
        val broken = EngineApi { throw IOException("no java here") }

        val failure = assertThrows<EngineApiException> { broken.call("devices") }

        assertThat(failure.message).isEqualTo("Could not start the Maestro engine: no java here")
    }

    @Test
    fun `closing ends the engine by closing its stdin`() {
        api.call("devices")

        api.close()

        assertThat(engines.single().isAlive).isFalse()
        assertThat(engines.single().exitValue()).isEqualTo(0)
        assertThat(Files.exists(stopped)).isTrue()
        assertThrows<EngineApiException> { api.call("devices") }
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out waiting" }
            Thread.sleep(20)
        }
    }
}
