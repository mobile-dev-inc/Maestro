package maestro.cli.analytics

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPInputStream

/**
 * Stands in for PostHog in a test, and keeps what it is sent. It also answers as the Maestro API does, when
 * analytics ask who a token belongs to and when a command asks which devices the cloud has, so that one
 * address serves a test for both.
 */
class PostHogStandIn : AutoCloseable {

    class Event(val name: String, val distinctId: String, val properties: Map<String, Any?>)

    private val json = jacksonObjectMapper()
    private val received = CopyOnWriteArrayList<Event>()
    private val server = MockWebServer()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/batch" -> {
                    received += eventsIn(request)
                    MockResponse().setBody("""{"status": 1}""")
                }
                "/v2/maestro-studio/user" -> MockResponse().setBody(
                    """{"id": "user-1", "email": "ada@example.com", "firstName": "Ada", "lastName": null, "status": "active", "role": "admin", "workOSOrgId": "workos-1"}"""
                )
                "/v2/maestro-studio/org" -> MockResponse().setBody(
                    """{"id": "org-1", "name": "Example", "quota": null, "metadata": {"pricing_plan": "CLOUD"}, "workOSOrgId": "workos-1"}"""
                )
                "/v2/device/list" -> MockResponse().setBody(
                    """{"ios": {"iPhone 16": ["18.2"]}, "android": {"Pixel 9": ["35", "34"]}}"""
                )
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    val url: String get() = "http://127.0.0.1:${server.port}"

    /** Every event sent so far, in the order it arrived. A client has sent all of its events by the time it exits. */
    fun events(): List<Event> = received.toList()

    /** The one event called [name]. */
    fun event(name: String): Event = received.single { it.name == name }

    private fun eventsIn(request: RecordedRequest): List<Event> {
        val body = if (request.getHeader("Content-Encoding") == "gzip") {
            GZIPInputStream(request.body.inputStream()).readBytes().decodeToString()
        } else {
            request.body.readUtf8()
        }
        val batch: Map<String, Any?> = json.readValue(body)
        @Suppress("UNCHECKED_CAST")
        return (batch["batch"] as List<Map<String, Any?>>).map {
            Event(it["event"] as String, it["distinct_id"] as String, it["properties"] as Map<String, Any?>)
        }
    }

    override fun close() {
        server.shutdown()
    }
}
