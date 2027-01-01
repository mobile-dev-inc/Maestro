package maestro.cli.util

import maestro.orchestra.util.Env.withDefaultEnvVars
import maestro.orchestra.util.Env.withInjectedShellEnvVars

/**
 * The variables a flow is given from outside the flow: what `maestro test`, `maestro record` and the MCP
 * server's `run` tool pass to the executor as a flow's env. The executor adds `MAESTRO_FILENAME` itself.
 */
object FlowEnv {

    /**
     * @param given the variables the caller named, with `-e` or in the tool's `env`.
     * @param deviceId the id of the device the flow runs on, which becomes `MAESTRO_DEVICE_UDID`.
     * @return [given], then the shell's `MAESTRO_*` variables that [given] does not name and that are not
     * empty, then the variables Maestro sets itself, which win over both: `MAESTRO_DEVICE_UDID`, and
     * `MAESTRO_SHARD_ID` and `MAESTRO_SHARD_INDEX`, which are always 1 and 0.
     */
    fun external(given: Map<String, String>, deviceId: String?): Map<String, String> =
        withShell(given).withDefaultEnvVars(deviceId = deviceId)

    /** [given] and the shell's `MAESTRO_*` variables, without the variables Maestro sets itself. */
    fun withShell(given: Map<String, String>): Map<String, String> = given.withInjectedShellEnvVars()
}
