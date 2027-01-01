package maestro.flowexecutor.maestro3.scriptengine

import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.Scripts
import java.net.URI

/**
 * The script port over GraalJS, sandboxed: a script reaches nothing of the host but the API it is given.
 *
 * Constructing one starts nothing and cannot throw: no JavaScript engine exists and no proxy is checked until
 * the first call, so the execution builds it before it is ready to catch anything.
 *
 * Not built yet: every script parses, and evaluating or executing one fails as "not built".
 *
 * @param proxy the proxy a script's HTTP requests go through, or null for none.
 * @param platform what a script reads as `maestro.platform`.
 * @param readFile the bytes of a file a script uploads, by what the script was given and the path as the
 * script writes it, or null when the script may not have it. The engine opens no file and resolves no path.
 */
@Suppress("UnusedPrivateProperty", "UnusedParameter") // Not built yet. The signatures are the final ones.
internal class GraalScripts(
    proxy: URI?,
    platform: DevicePlatform?,
    private val readFile: (scope: ScriptScope, reference: String) -> ByteArray?,
) : Scripts {

    override fun syntaxError(source: String): String? = null

    override fun evaluate(source: String, scope: ScriptScope): ScriptOutcome = notBuilt()

    override fun run(script: String, scope: ScriptScope): ScriptOutcome = notBuilt()

    override fun stop() = Unit

    override fun close() = Unit

    private fun notBuilt(): ScriptOutcome =
        ScriptOutcome.Threw(ScriptFailed(FailureCodes.SCRIPT_THREW, "not built"), console = emptyList())
}
