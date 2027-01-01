package maestro.flowexecutor.maestro3.scriptengine

import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.ScriptFailed
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.time.Duration

/**
 * What is wrong with [proxy] as the proxy for a script's HTTP requests, or null when it can be used or there is
 * none. A proxy that can be used has the scheme `http` or `https` in any case, a host, a port from 1 to 65535,
 * and no user info and no path. A lone `/` after the port is no path. A query or a fragment is not looked at.
 *
 * The message does not repeat the address, which may hold a password.
 */
internal fun proxyProblem(proxy: URI?): String? = when {
    proxy == null -> null
    proxy.scheme?.lowercase() !in PROXY_SCHEMES -> "the proxy for script HTTP has to be an http or https address"
    proxy.host.isNullOrEmpty() -> "the proxy for script HTTP has no host"
    proxy.port == -1 -> "the proxy for script HTTP has no port"
    proxy.port !in PROXY_PORTS -> "the proxy for script HTTP has a port that is not from 1 to 65535"
    proxy.userInfo != null -> "the proxy for script HTTP may not hold a user name or a password"
    proxy.path.orEmpty() !in NO_PATH -> "the proxy for script HTTP may not have a path"
    else -> null
}

private val PROXY_SCHEMES = setOf("http", "https")

/** The ports a proxy can be reached on. A URI takes any number for one. */
private val PROXY_PORTS = 1..65_535

/** What a URI that names no path has for one: nothing, or the lone `/` that ends the host and port. */
private val NO_PATH = setOf("", "/")

/**
 * One HTTP request of a script.
 *
 * @property body the text to send, or null for none.
 * @property form the fields of a multipart form by name, to send in place of [body], or null for no form.
 */
internal class ScriptHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: String?,
    val form: Map<String, FormField>?,
)

/** One field of a multipart form. */
internal sealed interface FormField {
    /** A field that is text. */
    class Text(val value: String) : FormField

    /**
     * A field that is a file: the name to send it under, and what it holds.
     *
     * @property mediaType the content type to send it with. Null, or text that is not a media type, sends none.
     */
    class Upload(val fileName: String, val mediaType: String?, val bytes: ByteArray) : FormField
}

/**
 * The response to a script's HTTP request.
 *
 * @property headers the response's headers, with each name in lower case. A header given more than once has
 * its values joined with a comma.
 */
internal class ScriptHttpResponse(val status: Int, val ok: Boolean, val body: String, val headers: Map<String, String>)

/**
 * The HTTP client of one script engine. Nothing is connected to until the first request.
 *
 * @param proxy the proxy every request goes through, or null to go directly. The execution has checked it
 * with [proxyProblem].
 */
internal class ScriptHttp(proxy: URI?) {

    private val client = lazy {
        OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .readTimeout(TIMEOUT)
            .writeTimeout(TIMEOUT)
            .callTimeout(TIMEOUT)
            // Set in both cases: with none set, the client asks the JVM's proxy selector, which reads system properties.
            .proxy(proxy?.let { Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(it.host, it.port)) } ?: Proxy.NO_PROXY)
            .build()
    }

    /** The requests of one evaluation, which a stop of that evaluation ends and no other. */
    fun requests(): ScriptRequests = ScriptRequests { client.value }

    /** Lets go of the connections that were kept open. */
    fun close() {
        if (client.isInitialized()) client.value.connectionPool.evictAll()
    }

    private companion object {
        /** How long a request may take, which is what 2.x gives one. */
        val TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}

/**
 * The HTTP requests of one evaluation. A script sends one at a time.
 *
 * @param client the client to send with. It is asked for at the first request.
 */
internal class ScriptRequests(private val client: () -> OkHttpClient) {

    /** The address of a request for a message: without its query, which may hold a token, and its fragment. */
    private val ScriptHttpRequest.address: String
        get() = url.substringBefore('?').substringBefore('#')

    /** The request that has been sent and whose response is not all here yet. */
    @Volatile
    private var waiting: Call? = null

    /** Whether [cancel] was called. It is called from another thread. */
    @Volatile
    private var cancelled = false

    /**
     * Sends [request] and waits for the response.
     *
     * @throws ScriptApiFailure when no response came, and when the request is one that cannot be sent.
     */
    fun send(request: ScriptHttpRequest): ScriptHttpResponse {
        val sent = client().newCall(toSend(request))
        // In this order, against the order in [cancel]: whichever comes second sees what the first wrote.
        waiting = sent
        if (cancelled) sent.cancel()
        try {
            return sent.execute().use { response ->
                ScriptHttpResponse(
                    status = response.code,
                    ok = response.isSuccessful,
                    body = response.body?.string().orEmpty(),
                    headers = response.headers.toMultimap().mapValues { (_, values) -> values.joinToString(",") },
                )
            }
        } catch (noResponse: IOException) {
            val message = "${request.method} ${request.address} got no response: ${noResponse.message}"
            throw ScriptApiFailure(ScriptFailed(FailureCodes.SCRIPT_HTTP_UNREACHABLE, message))
        } finally {
            waiting = null
        }
    }

    /**
     * Ends the request that is waiting for its response or reading it, and every request sent after this. Each
     * fails as one that got no response.
     */
    fun cancel() {
        cancelled = true
        waiting?.cancel()
    }

    /**
     * The request as the client sends it. The client refuses an address that is not HTTP, a method that cannot
     * have the body it is given or cannot go without one, a header it cannot write, and a form with no field.
     * The script asked for each of those, so each is the script's failure.
     */
    private fun toSend(request: ScriptHttpRequest): Request = try {
        val body = request.form?.let(::multipart) ?: request.body?.toRequestBody()
        val toSend = Request.Builder().url(request.url).method(request.method, body)
        request.headers.forEach { (name, value) -> toSend.addHeader(name, value) }
        toSend.build()
    } catch (refused: IllegalArgumentException) {
        throw cannotBeSent(request, refused)
    } catch (refused: IllegalStateException) {
        throw cannotBeSent(request, refused)
    }

    private fun cannotBeSent(request: ScriptHttpRequest, refused: RuntimeException) = ScriptApiFailure(
        ScriptFailed(FailureCodes.SCRIPT_THREW, "${request.method} ${request.address} cannot be sent: ${refused.message}"),
    )

    private fun multipart(form: Map<String, FormField>): MultipartBody {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        form.forEach { (name, field) ->
            when (field) {
                is FormField.Text -> body.addFormDataPart(name, field.value)
                is FormField.Upload -> body.addFormDataPart(name, field.fileName, field.bytes.toRequestBody(field.mediaType?.toMediaTypeOrNull()))
            }
        }
        return body.build()
    }
}
