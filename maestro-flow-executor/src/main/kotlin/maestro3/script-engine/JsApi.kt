package maestro.flowexecutor.maestro3.scriptengine

import maestro.flowexecutor.contract.ScriptFailed
import org.graalvm.polyglot.HostAccess
import org.graalvm.polyglot.Value
import org.graalvm.polyglot.proxy.ProxyObject

/**
 * What a part of the JavaScript API throws to fail the script with a failure of its own, in place of the one
 * any thrown script gets.
 */
internal class ScriptApiFailure(val failure: ScriptFailed) : RuntimeException(failure.message)

/**
 * The `http` object a script is given. A script can call the methods marked [HostAccess.Export] and nothing
 * else of it.
 *
 * Each method takes an address and, optionally, an object of options: `headers`, `body`, and for `request`
 * the `method`. It gives an object with `status`, `ok`, `body` and `headers`.
 */
internal class JsApi(private val http: ScriptHttp) {

    @HostAccess.Export
    @JvmOverloads
    fun get(url: String, options: Value? = null): ProxyObject = send("GET", url, options)

    @HostAccess.Export
    @JvmOverloads
    fun post(url: String, options: Value? = null): ProxyObject = send("POST", url, options)

    @HostAccess.Export
    @JvmOverloads
    fun put(url: String, options: Value? = null): ProxyObject = send("PUT", url, options)

    @HostAccess.Export
    @JvmOverloads
    fun delete(url: String, options: Value? = null): ProxyObject = send("DELETE", url, options)

    @HostAccess.Export
    @JvmOverloads
    fun request(url: String, options: Value? = null): ProxyObject = send(options.text("method") ?: "GET", url, options)

    private fun send(method: String, url: String, options: Value?): ProxyObject {
        val headers = options.member("headers")?.let { given -> given.memberKeys.associateWith { given.getMember(it).asText() } }
        val response = http.send(ScriptHttpRequest(method, url, headers.orEmpty(), body = options.text("body")))
        return ProxyObject.fromMap(
            mapOf(
                "status" to response.status,
                "ok" to response.ok,
                "body" to response.body,
                "headers" to ProxyObject.fromMap(response.headers),
            ),
        )
    }

    /** The member [name] of these options, or null when there are no options or it is not set. */
    private fun Value?.member(name: String): Value? = this?.takeIf { it.hasMembers() }?.getMember(name)?.takeUnless { it.isNull }

    /** This value as text. Inside a call from a script, a string's `toString` gives the name of its class. */
    private fun Value.asText(): String = if (isString) asString() else toString()

    /** The member [name] of these options when it is text, or null. */
    private fun Value?.text(name: String): String? = member(name)?.takeIf { it.isString }?.asString()
}
