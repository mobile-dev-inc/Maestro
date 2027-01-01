package maestro.flowexecutor.maestro2

import maestro.utils.HttpClient
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import kotlin.time.Duration.Companion.minutes

/** Builds the HTTP client a flow's scripts make their `http` requests with, when those go through a proxy. */
internal object ScriptHttpProxy {

    /**
     * A client that sends every request through [proxy]. Apart from the proxy it is the client the script
     * engine builds for itself when it is given none: the same name, timeouts and protocol. The engine keeps
     * those as the default of a constructor parameter, so they are repeated here.
     *
     * @throws IllegalArgumentException when [proxy] cannot be used: see [problemWith].
     */
    fun client(proxy: URI): OkHttpClient {
        problemWith(proxy)?.let { throw IllegalArgumentException(it) }
        return HttpClient.build(
            name = "GraalJsEngine",
            readTimeout = SCRIPT_TIMEOUT,
            writeTimeout = SCRIPT_TIMEOUT,
            callTimeout = SCRIPT_TIMEOUT,
            protocols = listOf(Protocol.HTTP_1_1),
        ).newBuilder()
            // Unresolved, so the proxy's name is looked up when a request is made, not when the client is built.
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(proxy.host, proxy.port)))
            .build()
    }

    /**
     * Why [proxy] cannot be used, or null when it can. A proxy is named by a scheme, a host and a port. The
     * scheme must be `http`, the only kind of proxy this client is given, and the host and the port must
     * both be written: a default port would send a flow's requests somewhere the caller did not name.
     * Anything else in the URI is ignored, a user name and password included: the proxy is not given them.
     */
    fun problemWith(proxy: URI): String? = when {
        !proxy.scheme.equals("http", ignoreCase = true) ->
            "The script HTTP proxy $proxy cannot be used: its scheme must be http"
        proxy.host.isNullOrBlank() -> "The script HTTP proxy $proxy cannot be used: it names no host"
        proxy.port < 0 -> "The script HTTP proxy $proxy cannot be used: it names no port"
        else -> null
    }

    private val SCRIPT_TIMEOUT = 5.minutes
}
