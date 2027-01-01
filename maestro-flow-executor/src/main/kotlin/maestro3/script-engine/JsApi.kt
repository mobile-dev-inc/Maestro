package maestro.flowexecutor.maestro3.scriptengine

import maestro.flowexecutor.contract.ScriptFailed

/**
 * What a part of the JavaScript API throws to fail the script with a failure of its own, in place of the one
 * any thrown script gets.
 */
internal class ScriptApiFailure(val failure: ScriptFailed) : RuntimeException(failure.message)
