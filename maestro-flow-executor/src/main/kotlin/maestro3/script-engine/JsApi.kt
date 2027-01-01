package maestro.flowexecutor.maestro3.scriptengine

import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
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
 * Each method takes an address and, optionally, an object of options: `headers`, `body`, `multipartForm`, and
 * for `request` the `method`. It gives an object with `status`, `ok`, `body` and `headers`.
 *
 * A field of `multipartForm` is text, or a file to upload written `{filePath: "data.txt"}`. This does not open
 * the file: it sends what [readFile] gives for the path as the script writes it. A file can say what it is,
 * `{filePath: "data.csv", mediaType: "text/csv"}`.
 *
 * @param http the requests of the evaluation this object is given to.
 * @param readFile the bytes of a file to upload, or null when the script may not have it.
 */
internal class JsApi(private val http: ScriptRequests, private val readFile: (reference: String) -> ByteArray?) {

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
        val headers = options.member("headers")?.members { it.asText() }.orEmpty()
        val form = options.member("multipartForm")?.members { formField(it) }
        val response = http.send(ScriptHttpRequest(method, url, headers, body = options.text("body"), form))
        return ProxyObject.fromMap(
            mapOf(
                "status" to response.status,
                "ok" to response.ok,
                "body" to response.body,
                "headers" to ProxyObject.fromMap(response.headers),
            ),
        )
    }

    private fun formField(field: Value): FormField {
        val path = field.member("filePath")?.asText() ?: return FormField.Text(field.asText())
        val bytes = readFile(path) ?: throw ScriptApiFailure(
            ScriptFailed(Maestro3FailureCodes.SCRIPT_UPLOAD_REFUSED, "`$path` cannot be uploaded: it is not a file in the workspace"),
        )
        return FormField.Upload(fileName = path.substringAfterLast('/'), mediaType = field.text("mediaType"), bytes)
    }

    /** The member [name] of these options, or null when there are no options or it is not set. */
    private fun Value?.member(name: String): Value? =
        this?.takeIf { it.hasMembers() }?.getMember(name)?.takeUnless { it.isNull }

    /** The members of this object by name, each read with [read]. */
    private fun <T> Value.members(read: (Value) -> T): Map<String, T> = memberKeys.associateWith { read(getMember(it)) }

    /** This value as text. Inside a call from a script, a string's `toString` gives the name of its class. */
    private fun Value.asText(): String = if (isString) asString() else toString()

    /** The member [name] of these options when it is text, or null. */
    private fun Value?.text(name: String): String? = member(name)?.takeIf { it.isString }?.asString()
}
