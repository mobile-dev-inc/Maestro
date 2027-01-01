package maestro.flowexecutor.maestro3.commands

import dev.mobile.devicecore.prototype.api.AppId

/** The platform of the device under test. A script reads it as `maestro.platform`. */
enum class DevicePlatform { Android, Ios }

/**
 * What a script can read, and all the script port is given. It does not change.
 *
 * @property env the variables a script can read.
 * @property mentioningFile the flow or script file whose commands or code are executing. A path a script
 * writes, for a file to upload, is resolved from it. It is set where a flow file's commands start and where a
 * `runScript` file starts, and nowhere else.
 */
internal data class ScriptScope(val env: Map<String, String>, val mentioningFile: MentioningFile)

/**
 * What a command can read while a flow executes. A scope does not change. It is passed down, and a `runFlow`
 * with `env` passes a [child] to what is inside it.
 *
 * The flow's header is evaluated before there is a scope, against a [ScriptScope]: the app is one of the
 * things the header gives. The one function that builds the starting scope makes it from the result.
 *
 * @property script what a script can read.
 * @property appId the app the flow tests, evaluated once when the flow starts. An execution whose flow names
 * no app ends before it has a scope.
 */
internal data class Scope(val script: ScriptScope, val appId: AppId) {
    /**
     * This scope with [env] added. A variable in [env] wins over one of the same name here.
     *
     * Not built yet: it gives this scope.
     */
    @Suppress("UnusedParameter") // Not built yet. The parameter is the function's final one.
    fun child(env: Map<String, String>): Scope = this
}

/**
 * The variables a flow starts with. Where a name is in more than one map, [external] wins over [flowEnv],
 * which wins over [base].
 *
 * @param base what the executor sets.
 * @param flowEnv the `env` of the flow's header.
 * @param external what the caller passes in.
 */
@Suppress("UnusedParameter") // Not built yet. The parameters are the function's final ones.
internal fun startingEnv(base: Map<String, String>, flowEnv: Map<String, String>, external: Map<String, String>): Map<String, String> =
    emptyMap()
