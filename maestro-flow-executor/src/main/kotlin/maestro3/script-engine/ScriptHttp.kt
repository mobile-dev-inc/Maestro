package maestro.flowexecutor.maestro3.scriptengine

import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.ScriptFailed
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
 * none.
 *
 * Not built yet: every proxy is accepted.
 */
@Suppress("UnusedParameter", "FunctionOnlyReturningConstant") // Not built yet. The signature is the final one.
internal fun proxyProblem(proxy: URI?): String? = null

/**
 * One HTTP request of a script.
 *
 * @property body the text to send, or null for none.
 */
internal class ScriptHttpRequest(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

/**
 * The response to a script's HTTP request.
 *
 * @property headers the response's headers, with each name in lower case. A header given more than once has
 * its values joined with a comma.
 */
internal class ScriptHttpResponse(val status: Int, val ok: Boolean, val body: String, val headers: Map<String, String>)

/**
 * A script's HTTP requests. Nothing is connected to until the first request.
 *
 * @param proxy the proxy every request goes through, or null to go directly. The execution has checked it
 * with [proxyProblem].
 */
internal class ScriptHttp(proxy: URI?) {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .readTimeout(TIMEOUT)
            .writeTimeout(TIMEOUT)
            .callTimeout(TIMEOUT)
            .apply { if (proxy != null) proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(proxy.host, proxy.port))) }
            .build()
    }

    /**
     * Sends [request] and waits for the response.
     *
     * @throws ScriptApiFailure when no response came.
     */
    fun send(request: ScriptHttpRequest): ScriptHttpResponse {
        val call = Request.Builder().url(request.url).method(request.method, request.body?.toRequestBody())
        request.headers.forEach { (name, value) -> call.addHeader(name, value) }
        try {
            return client.newCall(call.build()).execute().use { response ->
                ScriptHttpResponse(
                    status = response.code,
                    ok = response.isSuccessful,
                    body = response.body?.string().orEmpty(),
                    headers = response.headers.toMultimap().mapValues { (_, values) -> values.joinToString(",") },
                )
            }
        } catch (noResponse: IOException) {
            val message = "${request.method} ${request.url} got no response: ${noResponse.message}"
            throw ScriptApiFailure(ScriptFailed(FailureCodes.SCRIPT_HTTP_UNREACHABLE, message))
        }
    }

    private companion object {
        /** How long a request may take, which is what 2.x gives one. */
        val TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}
