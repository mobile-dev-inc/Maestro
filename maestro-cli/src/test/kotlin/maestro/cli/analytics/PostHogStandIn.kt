package maestro.cli.analytics

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import okhttp3.MultipartReader
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPInputStream

/**
 * Stands in for PostHog in a test, and keeps what it is sent. It also answers as the Maestro API does, so that
 * one address serves a test for both: when analytics ask who a token belongs to, when a command asks which
 * devices the cloud has, and when flows or the files of a run are sent to it, which it keeps too.
 */
class PostHogStandIn : AutoCloseable {

    class Event(val name: String, val distinctId: String, val properties: Map<String, Any?>)

    /** An upload of flows: who sent it, what it asked for, and the files that came with it, by the name of their part. */
    class Upload(val project: String, val authorization: String?, val request: Map<String, Any?>, val files: Map<String, String>)

    /** The files of a run, sent to be analysed. */
    class Analysis(val authorization: String?, val files: Map<String, Any?>)

    private val json = jacksonObjectMapper()
    private val received = CopyOnWriteArrayList<Event>()
    private val uploaded = CopyOnWriteArrayList<Upload>()
    private val analysed = CopyOnWriteArrayList<Analysis>()
    private val server = MockWebServer()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (val path = request.path.orEmpty()) {
                "/batch" -> {
                    received += eventsIn(request)
                    MockResponse().setBody("""{"status": 1}""")
                }
                "/v2/analyze" -> {
                    analysed += Analysis(request.getHeader("Authorization"), json.readValue(request.body.readUtf8()))
                    MockResponse().setBody(
                        """{"htmlReport": "<html>the report</html>", "output": "The analysis is at {{outputFilePath}}", "insights": []}"""
                    )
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
                else -> when (val upload = UPLOAD.matchEntire(path)) {
                    null -> MockResponse().setResponseCode(404)
                    else -> {
                        uploaded += uploadIn(upload.groupValues[1], request)
                        MockResponse().setBody(
                            """{"orgId": "org-1", "uploadId": "upload-1", "appId": "app-1", "appBinaryId": "binary-1", "deviceConfiguration": """ +
                                """{"platform": "ANDROID", "deviceName": "pixel_6", "orientation": "PORTRAIT", "osVersion": "34", "displayInfo": "pixel_6", "deviceLocale": "en_US"}}"""
                        )
                    }
                }
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    val url: String get() = "http://127.0.0.1:${server.port}"

    /** Every event sent so far, in the order it arrived. A client has sent all of its events by the time it exits. */
    fun events(): List<Event> = received.toList()

    /** The one event called [name]. */
    fun event(name: String): Event = received.single { it.name == name }

    /** Every upload of flows so far. */
    fun uploads(): List<Upload> = uploaded.toList()

    /** Every run sent to be analysed so far. */
    fun analyses(): List<Analysis> = analysed.toList()

    private fun uploadIn(project: String, request: RecordedRequest): Upload {
        val boundary = Regex("boundary=\"?([^\";]+)\"?").find(request.getHeader("Content-Type")!!)!!.groupValues[1]
        val parts = mutableMapOf<String, String>()
        MultipartReader(request.body, boundary).use { reader ->
            while (true) {
                val part = reader.nextPart() ?: break
                val name = Regex("name=\"([^\"]+)\"").find(part.headers["Content-Disposition"].orEmpty())!!.groupValues[1]
                parts[name] = part.body.readUtf8()
            }
        }
        return Upload(project, request.getHeader("Authorization"), json.readValue(parts.getValue("request")), parts - "request")
    }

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

    private companion object {
        val UPLOAD = Regex("/v2/project/([^/]+)/runMaestroTest")
    }
}
