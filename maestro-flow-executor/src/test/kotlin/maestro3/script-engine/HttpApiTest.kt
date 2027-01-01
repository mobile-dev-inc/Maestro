package maestro.flowexecutor.maestro3.scriptengine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_HTTP_UNREACHABLE
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.SCRIPT_UPLOAD_REFUSED
import maestro.flowexecutor.maestro3.commands.MentioningFile
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.ScriptValue
import maestro.flowexecutor.maestro3.commands.Scripts
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.Test
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * The `http` object and the `json` function a script is given, against an HTTP server on this machine. A script
 * reads the server's address from the variable `URL`.
 */
class HttpApiTest {

    @Test
    fun `get returns status, body and headers`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(CREATED).setBody("hello").setHeader("X-Kind", "greeting"))

        // A header's name is in lower case, as 2.x gives it.
        val outcome = evaluate(
            """(() => { const r = http.get(URL); return [r.status, r.ok, r.body, r.headers["x-kind"]] })()""",
            server,
        )

        val expected = listOf(
            ScriptValue.Number(CREATED.toDouble()),
            ScriptValue.Bool(true),
            ScriptValue.Text("hello"),
            ScriptValue.Text("greeting"),
        )
        assertThat(outcome).isEqualTo(returned(ScriptValue.ListOf(expected)))
        val request = taken(server)
        assertThat(request?.method).isEqualTo("GET")
        assertThat(request?.path).isEqualTo(PATH)
    }

    @Test
    fun `a response kept in output is read as data by the next evaluation`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(CREATED).setBody("hello").setHeader("X-Kind", "greeting"))

        val read = newEngine().use { scripts ->
            scripts.run("output.response = http.get(URL)", scope(server.url(PATH).toString()))
            scripts.evaluate("""(() => { const r = output.response; return [r.status, r.ok, r.body, r.headers["x-kind"]] })()""", scope(NOWHERE))
        }

        val expected = listOf(
            ScriptValue.Number(CREATED.toDouble()),
            ScriptValue.Bool(true),
            ScriptValue.Text("hello"),
            ScriptValue.Text("greeting"),
        )
        assertThat(read).isEqualTo(returned(ScriptValue.ListOf(expected)))
    }

    @Test
    fun `post sends a body and headers`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(OK))

        val script = """http.post(URL, {body: "the payload", headers: {"X-Token": "secret"}}).status"""

        val outcome = evaluate(script, server)

        assertThat(outcome).isEqualTo(returned(ScriptValue.Number(OK.toDouble())))
        val request = taken(server)
        assertThat(request?.method).isEqualTo("POST")
        assertThat(request?.body?.readUtf8()).isEqualTo("the payload")
        assertThat(request?.getHeader("X-Token")).isEqualTo("secret")
    }

    @Test
    fun `put, delete and request reach the server with their method`() = withServer { server ->
        repeat(REQUESTS) { server.enqueue(MockResponse().setResponseCode(OK)) }
        val calls = listOf("""http.put(URL, {body: "b"})""", "http.delete(URL)", """http.request(URL, {method: "PATCH", body: "b"})""")
            .joinToString(prefix = "[", postfix = "]") { "$it.status" }

        val outcome = evaluate(calls, server)

        assertThat(outcome).isEqualTo(returned(ScriptValue.ListOf(List(REQUESTS) { ScriptValue.Number(OK.toDouble()) })))
        assertThat(List(REQUESTS) { taken(server)?.method }).containsExactly("PUT", "DELETE", "PATCH").inOrder()
    }

    /** The script decides what a status means: one that is not a success is not a failure of the script. */
    @Test
    fun `a response that is not a success is a value, with ok false`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(NOT_FOUND).setBody("no such thing"))

        val outcome = evaluate("(() => { const r = http.get(URL); return [r.status, r.ok, r.body] })()", server)

        val expected =
            listOf(ScriptValue.Number(NOT_FOUND.toDouble()), ScriptValue.Bool(false), ScriptValue.Text("no such thing"))
        assertThat(outcome).isEqualTo(returned(ScriptValue.ListOf(expected)))
    }

    @Test
    fun `request with no method is a GET`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(OK))

        val outcome = evaluate("http.request(URL).status", server)

        assertThat(outcome).isEqualTo(returned(ScriptValue.Number(OK.toDouble())))
        assertThat(taken(server)?.method).isEqualTo("GET")
    }

    @Test
    fun `a response header given twice is one value, joined with a comma`() = withServer { server ->
        server.enqueue(MockResponse().addHeader("X-Kind", "one").addHeader("X-Kind", "two"))

        val outcome = evaluate("""http.get(URL).headers["x-kind"]""", server)

        assertThat(outcome).isEqualTo(returned(ScriptValue.Text("one,two")))
    }

    @Test
    fun `a response with no body has an empty body`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(NO_CONTENT))

        val outcome = evaluate("http.get(URL).body", server)

        assertThat(outcome).isEqualTo(returned(ScriptValue.Text("")))
    }

    /** The server says how long the body is, sends less, and hangs up. */
    @Test
    fun `a response that is cut off is script_http_unreachable`() = withServer { server ->
        server.enqueue(MockResponse().setBody("a body that does not all arrive").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))

        val outcome = evaluate("http.get(URL).body", server)

        assertThat(outcome).isInstanceOf(ScriptOutcome.Threw::class.java)
        assertThat((outcome as ScriptOutcome.Threw).failure.code).isEqualTo(SCRIPT_HTTP_UNREACHABLE)
    }

    @Test
    fun `a number for a header or for a field of a form is sent as its text`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(OK))

        val outcome =
            evaluate("""http.post(URL, {headers: {"X-Count": 5}, multipartForm: {count: 7}}).status""", server)

        assertThat(outcome).isEqualTo(returned(ScriptValue.Number(OK.toDouble())))
        val request = taken(server)
        assertThat(request?.getHeader("X-Count")).isEqualTo("5")
        assertThat(part(request?.body?.readUtf8(), "count")).endsWith("\r\n\r\n7")
    }

    @Test
    fun `a form is what is sent when a body is given beside it`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(OK))

        val outcome =
            evaluate("""http.post(URL, {body: "the body", multipartForm: {note: "the form"}}).status""", server)

        assertThat(outcome).isEqualTo(returned(ScriptValue.Number(OK.toDouble())))
        val sent = taken(server)?.body?.readUtf8()
        assertThat(part(sent, "note")).endsWith("\r\n\r\nthe form")
        assertThat(sent).doesNotContain("the body")
    }

    @Test
    fun `json parses a body`() = withServer { server ->
        server.enqueue(MockResponse().setBody("""{"name": "Ann", "tags": ["a", "b"], "age": 30}"""))

        val script = """(() => { const parsed = json(http.get(URL).body); return [parsed.name, parsed.tags[1], parsed.age] })()"""

        val outcome = evaluate(script, server)

        val expected = listOf(ScriptValue.Text("Ann"), ScriptValue.Text("b"), ScriptValue.Number(AGE))
        assertThat(outcome).isEqualTo(returned(ScriptValue.ListOf(expected)))
    }

    /** The port is one a server has just given up, so nothing answers on it. */
    @Test
    fun `a request that gets no response is script_http_unreachable`() {
        val closed = MockWebServer().let { server ->
            server.start()
            server.url(PATH).toString().also { server.shutdown() }
        }

        val outcome = newEngine().use { it.evaluate("http.get(URL).status", scope(closed)) }

        assertThat(outcome).isInstanceOf(ScriptOutcome.Threw::class.java)
        assertThat((outcome as ScriptOutcome.Threw).failure.code).isEqualTo(SCRIPT_HTTP_UNREACHABLE)
    }

    /**
     * In turn: an address that is not HTTP, twice; a `POST` with nothing to send; a form with no field; and a
     * header that holds a line break. The script asked for each, so each is the script's failure, and nothing is
     * sent.
     */
    @Test
    fun `a request that cannot be sent fails the script as script_threw`() = withServer { server ->
        repeat(REQUESTS) { server.enqueue(MockResponse().setResponseCode(OK)) }
        val cannotBeSent = listOf(
            """http.get("file:///etc/hosts")""",
            """http.get("ftp://flows.invalid/things")""",
            """http.post(URL)""",
            """http.post(URL, {multipartForm: {}})""",
            """http.get(URL, {headers: {"X-Token": "one\ntwo"}})""",
        )

        newEngine().use { scripts ->
            cannotBeSent.forEach { script ->
                val outcome = scripts.evaluate(script, scope(server.url(PATH).toString()))

                assertWithMessage(script).that(outcome).isInstanceOf(ScriptOutcome.Threw::class.java)
                assertWithMessage(script).that((outcome as ScriptOutcome.Threw).failure.code).isEqualTo(SCRIPT_THREW)
                assertWithMessage(script).that(server.requestCount).isEqualTo(0)
            }
        }
    }

    /**
     * A failure's message goes into events and logs, and a query is where an address holds a token. In turn: a
     * request that got no response, and one that cannot be sent.
     */
    @Test
    fun `the failure of a request does not repeat the query of its address`() {
        val closed = MockWebServer().let { server ->
            server.start()
            server.url(PATH).toString().also { server.shutdown() }
        }

        val outcomes = newEngine().use { scripts ->
            listOf("http.get(URL).status", "http.post(URL).status").map { scripts.evaluate(it, scope("$closed?token=secret")) }
        }

        outcomes.forEach { outcome ->
            assertThat(outcome).isInstanceOf(ScriptOutcome.Threw::class.java)
            val message = (outcome as ScriptOutcome.Threw).failure.message
            assertThat(message).contains(PATH)
            assertThat(message).doesNotContain("secret")
        }
    }

    /**
     * The address the script asks for is one no server has, so the answer can only have come from the proxy,
     * which is a second server on this machine. A proxy is asked for the whole address, not the path alone.
     */
    @Test
    fun `requests go through the proxy when one is given`() = withServer { proxy ->
        proxy.enqueue(MockResponse().setBody("from the proxy"))
        val proxyUri = URI("http://${proxy.hostName}:${proxy.port}")

        val outcome = GraalScripts(proxyUri, platform = null) { _, _ -> null }.use { scripts ->
            scripts.evaluate("http.get(URL).body", scope(NOWHERE))
        }

        assertThat(outcome).isEqualTo(returned(ScriptValue.Text("from the proxy")))
        assertThat(taken(proxy)?.requestLine).startsWith("GET $NOWHERE ")
    }

    /**
     * The JVM's own proxy settings are the process's, not the caller's. For the length of the case they name a
     * port nothing listens on, and say that no host is exempt, so a request that went by them would get no
     * response.
     */
    @Test
    fun `requests go directly when no proxy is given, whatever proxy the JVM is set to use`() = withServer { server ->
        server.enqueue(MockResponse().setBody("directly"))
        val deadPort = MockWebServer().let { dead ->
            dead.start()
            dead.port.also { dead.shutdown() }
        }
        val settings =
            mapOf("http.proxyHost" to "127.0.0.1", "http.proxyPort" to "$deadPort", "http.nonProxyHosts" to "")
        val before = settings.keys.associateWith { System.getProperty(it) }
        settings.forEach { (name, value) -> System.setProperty(name, value) }

        val outcome = try {
            evaluate("http.get(URL).body", server)
        } finally {
            before.forEach { (name, value) -> if (value == null) System.clearProperty(name) else System.setProperty(name, value) }
        }

        assertThat(outcome).isEqualTo(returned(ScriptValue.Text("directly")))
        assertThat(taken(server)?.path).isEqualTo(PATH)
    }

    /** No file called `data.txt` exists: what is sent can only be what the read function returned. */
    @Test
    fun `a file upload sends what the read function gives`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(OK))
        val asked = CopyOnWriteArrayList<Pair<ScriptScope, String>>()
        val given = scope(server.url(PATH).toString())
        val scripts = GraalScripts(proxy = null, platform = null) { scope, reference ->
            asked += scope to reference
            "what the read function gave".toByteArray()
        }

        val outcome = scripts.use { it.evaluate(UPLOAD.format("data.txt"), given) }

        assertThat(outcome).isEqualTo(returned(ScriptValue.Number(OK.toDouble())))
        assertThat(asked).containsExactly(given to "data.txt")
        val request = taken(server)
        assertThat(request?.method).isEqualTo("POST")
        assertThat(request?.getHeader("Content-Type")).startsWith("multipart/form-data")
        assertThat(request?.body?.readUtf8()).contains("what the read function gave")
    }

    @Test
    fun `a text field beside a file field is sent`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(OK))
        val scripts = GraalScripts(proxy = null, platform = null) { _, _ -> "what the file holds".toByteArray() }
        val script = """http.post(URL, {multipartForm: {note: "a note", data: {filePath: "data.txt"}}}).status"""

        val outcome = scripts.use { it.evaluate(script, scope(server.url(PATH).toString())) }

        assertThat(outcome).isEqualTo(returned(ScriptValue.Number(OK.toDouble())))
        val sent = taken(server)?.body?.readUtf8()
        assertThat(part(sent, "note")).endsWith("\r\n\r\na note")
        assertThat(part(sent, "data")).endsWith("\r\n\r\nwhat the file holds")
    }

    @Test
    fun `an upload is sent under the last segment of its path`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(OK))

        val outcome = upload("""{filePath: "sub/folder/data.txt"}""", server)

        assertThat(outcome).isEqualTo(returned(ScriptValue.Number(OK.toDouble())))
        assertThat(part(taken(server)?.body?.readUtf8(), "data")).contains("filename=\"data.txt\"")
    }

    @Test
    fun `an upload's mediaType is the content type of its part`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(OK))

        val outcome = upload("""{filePath: "data.csv", mediaType: "text/csv"}""", server)

        assertThat(outcome).isEqualTo(returned(ScriptValue.Number(OK.toDouble())))
        assertThat(part(taken(server)?.body?.readUtf8(), "data")).contains("Content-Type: text/csv\r\n")
    }

    /** As 2.x: a `mediaType` that cannot be read as one is the same as none, and is not an error. */
    @Test
    fun `an upload with no mediaType, or one that is not a media type, has no content type`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(OK))
        server.enqueue(MockResponse().setResponseCode(OK))

        val outcomes = listOf("""{filePath: "data.csv"}""", """{filePath: "data.csv", mediaType: "not a media type"}""")
            .map { upload(it, server) }

        assertThat(outcomes).containsExactly(returned(ScriptValue.Number(OK.toDouble())), returned(ScriptValue.Number(OK.toDouble())))
        repeat(outcomes.size) {
            val sent = part(taken(server)?.body?.readUtf8(), "data")
            assertThat(sent).endsWith("\r\n\r\nwhat the file holds")
            assertThat(sent).doesNotContain("Content-Type")
        }
    }

    /**
     * An engine that sent nothing at all would pass this, so the same engine first uploads a file the read
     * function gives. The refused upload then fails the script and no second request arrives.
     */
    @Test
    fun `an upload the read function refuses fails the script`() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(OK))
        server.enqueue(MockResponse().setResponseCode(OK))
        val address = scope(server.url(PATH).toString())
        val scripts = GraalScripts(proxy = null, platform = null) { _, reference ->
            if (reference == "allowed.txt") "allowed".toByteArray() else null
        }

        scripts.use {
            assertWithMessage("an upload the read function gives, before one it refuses")
                .that(it.evaluate(UPLOAD.format("allowed.txt"), address)).isEqualTo(returned(ScriptValue.Number(OK.toDouble())))

            val refused = it.evaluate(UPLOAD.format("refused.txt"), address)

            assertThat(refused).isInstanceOf(ScriptOutcome.Threw::class.java)
            assertThat((refused as ScriptOutcome.Threw).failure.code).isEqualTo(SCRIPT_UPLOAD_REFUSED)
            // The engine is told only that the script may not have the file. Why is the read function's to know.
            assertThat(refused.failure.message).contains("refused.txt")
            assertThat(refused.failure.message).doesNotContain("workspace")
            assertThat(server.requestCount).isEqualTo(1)
        }
    }

    /** Evaluates [script] in a new engine, with [server]'s address as the variable `URL`. */
    private fun evaluate(script: String, server: MockWebServer): ScriptOutcome =
        newEngine().use { it.evaluate(script, scope(server.url(PATH).toString())) }

    /** Posts a form whose field `data` is [field], in a new engine that reads every file as the same text. */
    private fun upload(field: String, server: MockWebServer): ScriptOutcome =
        GraalScripts(proxy = null, platform = null) { _, _ -> "what the file holds".toByteArray() }
            .use { it.evaluate("http.post(URL, {multipartForm: {data: $field}}).status", scope(server.url(PATH).toString())) }

    private fun newEngine(): Scripts = GraalScripts(proxy = null, platform = null) { _, _ -> null }

    private fun scope(url: String) = ScriptScope(env = mapOf("URL" to url), mentioningFile = object : MentioningFile {})

    private fun returned(value: ScriptValue) = ScriptOutcome.Returned(value, console = emptyList())

    /** The next request [server] received, or null when none arrives in a second. */
    private fun taken(server: MockWebServer): RecordedRequest? = server.takeRequest(1, TimeUnit.SECONDS)

    /** The part of the multipart [body] for the field [name], its headers and then what it holds, or null for none. */
    private fun part(body: String?, name: String): String? = body?.split("\r\n--")?.firstOrNull { "name=\"$name\"" in it }

    private fun withServer(use: (MockWebServer) -> Unit) = MockWebServer().use(use)

    private companion object {
        const val PATH = "/things"
        const val OK = 200
        const val CREATED = 201
        const val NO_CONTENT = 204
        const val NOT_FOUND = 404
        const val REQUESTS = 3
        const val AGE = 30.0

        /** An address no server has: `.invalid` is a name that never resolves. */
        const val NOWHERE = "http://flows.invalid/things"

        /** A script that uploads the file `%s` and gives the response's status. 2.x's shape for an upload. */
        const val UPLOAD = """http.post(URL, {multipartForm: {data: {filePath: "%s"}}}).status"""
    }
}
