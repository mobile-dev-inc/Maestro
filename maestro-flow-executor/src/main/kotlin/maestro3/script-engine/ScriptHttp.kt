package maestro.flowexecutor.maestro3.scriptengine

import java.net.URI

/**
 * What is wrong with [proxy] as the proxy for a script's HTTP requests, or null when it can be used or there is
 * none.
 *
 * Not built yet: every proxy is accepted.
 */
@Suppress("UnusedParameter", "FunctionOnlyReturningConstant") // Not built yet. The signature is the final one.
internal fun proxyProblem(proxy: URI?): String? = null
