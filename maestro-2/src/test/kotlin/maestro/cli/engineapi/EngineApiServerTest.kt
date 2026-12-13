package maestro.cli.engineapi

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.BufferedReader
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class EngineApiServerTest {

    private val toServer = PipedOutputStream()
    private val fromServer = PipedInputStream(1 shl 16)
    private lateinit var answers: BufferedReader
    private lateinit var server: EngineApiServer
    private lateinit var serving: Thread

    private fun serve(methods: Map<String, EngineApiMethod>) {
        server = EngineApiServer(PipedInputStream(toServer), PipedOutputStream(fromServer), methods)
        answers = fromServer.bufferedReader()
        serving = thread { server.serve() }
    }

    private fun send(line: String) {
        toServer.write((line + "\n").toByteArray())
        toServer.flush()
    }

    private fun answer(): JsonObject = Json.parseToJsonElement(answers.readLine()).jsonObject

    @AfterEach
    fun closeInput() {
        toServer.close()
        serving.join(TimeUnit.SECONDS.toMillis(10))
        assertThat(serving.isAlive).isFalse()
    }

    @Test
    fun `a request is answered with the result of its method`() {
        serve(mapOf("greet" to { params, _ -> buildJsonObject { put("greeting", "hello " + params.string("name")) } }))

        send("""{"id": 7, "method": "greet", "params": {"name": "you"}}""")

        assertThat(answer().toString()).isEqualTo("""{"id":7,"result":{"greeting":"hello you"}}""")
    }

    @Test
    fun `a method that fails is answered with its message`() {
        serve(
            mapOf(
                "refuse" to { _, _ -> throw EngineApiError("Failed to inspect screen: no such device") },
                "break" to { _, _ -> throw IllegalStateException("something broke") },
            )
        )

        send("""{"id": 1, "method": "refuse"}""")
        assertThat(answer().toString()).isEqualTo("""{"id":1,"error":{"message":"Failed to inspect screen: no such device"}}""")

        send("""{"id": 2, "method": "break"}""")
        assertThat(answer().toString()).isEqualTo("""{"id":2,"error":{"message":"something broke"}}""")
    }

    @Test
    fun `an unknown method is answered with an error`() {
        serve(emptyMap())

        send("""{"id": 1, "method": "fly"}""")

        assertThat(answer().toString()).isEqualTo("""{"id":1,"error":{"message":"Unknown method: fly"}}""")
    }

    @Test
    fun `a request that takes long does not hold up the ones after it`() {
        val release = CountDownLatch(1)
        serve(
            mapOf(
                "slow" to { _, _ -> release.await(); JsonObject(emptyMap()) },
                "fast" to { _, _ -> JsonObject(emptyMap()) },
            )
        )

        send("""{"id": 1, "method": "slow"}""")
        send("""{"id": 2, "method": "fast"}""")

        assertThat(answer().getValue("id").jsonPrimitive.long).isEqualTo(2)
        release.countDown()
        assertThat(answer().getValue("id").jsonPrimitive.long).isEqualTo(1)
    }

    @Test
    fun `what a method tells meanwhile goes out ahead of its answer, and names its request`() {
        serve(
            mapOf(
                "run" to { _, emit ->
                    emit("command", buildJsonObject { put("id", "1"); put("status", "running") })
                    emit("command", buildJsonObject { put("id", "1"); put("status", "completed") })
                    buildJsonObject { put("status", "passed") }
                },
            )
        )

        send("""{"id": 4, "method": "run"}""")

        assertThat(answers.readLine()).isEqualTo("""{"event":"command","request":4,"data":{"id":"1","status":"running"}}""")
        assertThat(answers.readLine()).isEqualTo("""{"event":"command","request":4,"data":{"id":"1","status":"completed"}}""")
        assertThat(answers.readLine()).isEqualTo("""{"id":4,"result":{"status":"passed"}}""")
    }

    @Test
    fun `what is not about any one request goes out as an event that names none`() {
        serve(mapOf("ping" to { _, _ -> JsonObject(emptyMap()) }))

        server.emit("connected", buildJsonObject { put("device_id", "emulator-5554") })

        assertThat(answers.readLine()).isEqualTo("""{"event":"connected","data":{"device_id":"emulator-5554"}}""")
    }

    @Test
    fun `a line that is not a request is passed over`() {
        serve(mapOf("ping" to { _, _ -> JsonObject(emptyMap()) }))

        send("not json")
        send("""{"method": "ping"}""")
        send("")
        send("""{"id": 3, "method": "ping"}""")

        assertThat(answer().toString()).isEqualTo("""{"id":3,"result":{}}""")
    }
}
