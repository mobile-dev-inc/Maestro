package maestro.flowexecutor.maestro3.commands

/**
 * The failure codes Maestro 3 gives that the contract's list does not have yet. Every other code is one of the
 * contract's `FailureCodes`. These are here until the contract's list takes them.
 */
internal object Maestro3FailureCodes {
    /** `ExpectationFailed`: no element matched, or a wait for one timed out. */
    const val ELEMENT_NOT_FOUND = "element_not_found"

    /** `ExpectationFailed`: the element was found and something was in the way of it. */
    const val ELEMENT_BLOCKED = "element_blocked"

    /** `ExpectationFailed`: a wait for an element to go away timed out. */
    const val ELEMENT_STILL_VISIBLE = "element_still_visible"

    /** `ExpectationFailed`: the screen could not be read, or the input could not be sent. */
    const val SCREEN_UNREADABLE = "screen_unreadable"

    /** `ExpectationFailed`: the app did not start. */
    const val APP_LAUNCH_FAILED = "app_launch_failed"

    /** `FlowInvalid`: a value does not fit its field. */
    const val VALUE_INVALID = "value_invalid"

    /** `FlowInvalid`: the command is not built, or not supported on this platform. */
    const val COMMAND_UNSUPPORTED = "command_unsupported"

    /** `FlowInvalid`: the flow names no app and its caller gave none. The execution ends before its first step. */
    const val APP_ID_MISSING = "app_id_missing"

    /** `FlowInvalid`: the name given for an artifact cannot be used. */
    const val ARTIFACT_NAME_INVALID = "artifact_name_invalid"

    /** `ScriptFailed`: a script used a part of the 2.x JavaScript API that is not built yet. */
    const val SCRIPT_API_NOT_BUILT = "script_api_not_built"

    /** `ScriptFailed`: a script asked to upload a file it may not have, such as one outside the workspace. */
    const val SCRIPT_UPLOAD_REFUSED = "script_upload_refused"

    /** `DeviceUnavailable`: the connection to the device failed. */
    const val DEVICE_TRANSPORT_FAILED = "device_transport_failed"

    /** `InternalError`: the caller set an execution option that is not built yet. */
    const val OPTION_NOT_BUILT = "option_not_built"

    /** `InternalError`: the proxy the caller gave for script HTTP cannot be used. */
    const val SCRIPT_PROXY_UNUSABLE = "script_proxy_unusable"

    /** `InternalError`: a stage of teardown did not end inside its cap. */
    const val TEARDOWN_TIMED_OUT = "teardown_timed_out"
}
