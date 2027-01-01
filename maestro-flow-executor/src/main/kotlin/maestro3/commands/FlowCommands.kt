package maestro.flowexecutor.maestro3.commands

/**
 * The keys every command takes.
 *
 * @property optional whether a failed expectation becomes a warning.
 * @property description what to call the step, in place of the generated description.
 */
internal data class CommonKeys(val optional: Expr<Boolean>, val description: Expr<String>?)

/** A command as written in a flow. One command gives a step each time it is reached. */
internal sealed interface FlowCommand {
    /** The command's name in YAML, such as `tapOn`. */
    val name: String

    /** The keys every command takes. */
    val common: CommonKeys

    /** The lines the command takes up. */
    val at: SourceRange
}

/** A command the interpreter executes itself: a condition, a loop, a subflow, a script. */
internal sealed interface ControlCommand : FlowCommand

/** A command that is evaluated to one [DeviceStep]. */
internal sealed interface DeviceCommand : FlowCommand

/** What a `runFlow` executes: a flow file, or the commands written under it. Never both, and never neither. */
internal sealed interface FlowToRun {
    /** The commands of another flow file. */
    data class InFile(val file: SubflowRef) : FlowToRun

    /** The commands written under the `runFlow`. */
    data class Inline(val commands: List<FlowCommand>) : FlowToRun
}

/**
 * `runFlow`: the commands of another flow file, or the commands written under it.
 *
 * @property whenCondition the `when:` key.
 * @property env variables the commands inside can read.
 */
internal data class RunFlowCommand(
    val flow: FlowToRun,
    val whenCondition: Condition?,
    val env: Map<String, Expr<String>>,
    override val common: CommonKeys,
    override val at: SourceRange,
) : ControlCommand {
    override val name: String get() = "runFlow"
}

/**
 * `repeat`: its commands a number of times, or for as long as a condition holds.
 *
 * A flow may give both keys. They combine, as in 2.x: the loop ends at whichever comes first, the count
 * reached or the condition no longer holding. A `repeat` with neither key does not load, so the loader never
 * builds one.
 *
 * @property times the `times:` key, or null when the flow does not give it.
 * @property whileCondition the `while:` key, or null when the flow does not give it.
 */
internal data class RepeatCommand(
    val times: Expr<Int>?,
    val whileCondition: Condition?,
    val commands: List<FlowCommand>,
    override val common: CommonKeys,
    override val at: SourceRange,
) : ControlCommand {
    override val name: String get() = "repeat"
}

/** `retry`: its commands again, up to [maxRetries] more times, while they fail an expectation. */
internal data class RetryCommand(
    val maxRetries: Expr<Int>,
    val commands: List<FlowCommand>,
    override val common: CommonKeys,
    override val at: SourceRange,
) : ControlCommand {
    override val name: String get() = "retry"
}

/**
 * `runScript`: a JavaScript file.
 *
 * @property whenCondition the `when:` key.
 * @property env variables the script can read.
 */
internal data class RunScriptCommand(
    val script: ScriptFile,
    val whenCondition: Condition?,
    val env: Map<String, Expr<String>>,
    override val common: CommonKeys,
    override val at: SourceRange,
) : ControlCommand {
    override val name: String get() = RUN_SCRIPT
}

private const val RUN_SCRIPT = "runScript"

/**
 * The names of the commands whose step never touches the device, so the screen says nothing about how such a
 * step ended. A step is told by its command's name where only its events are at hand.
 */
internal val COMMANDS_THAT_NEVER_TOUCH_THE_DEVICE: Set<String> = setOf(RUN_SCRIPT)

/** `tapOn`: one tap on an element or at a point. */
internal data class TapOnCommand(
    val target: ElementOrPoint,
    override val common: CommonKeys,
    override val at: SourceRange,
) : DeviceCommand {
    override val name: String get() = "tapOn"
}

/** `assertVisible`: the element is on screen. */
internal data class AssertVisibleCommand(
    val element: Element,
    override val common: CommonKeys,
    override val at: SourceRange,
) : DeviceCommand {
    override val name: String get() = "assertVisible"
}

/** `inputText`: types into the focused field. */
internal data class InputTextCommand(
    val text: Expr<String>,
    override val common: CommonKeys,
    override val at: SourceRange,
) : DeviceCommand {
    override val name: String get() = "inputText"
}

/**
 * `launchApp`: starts an app.
 *
 * @property appId the app, or null for the app the flow tests.
 */
internal data class LaunchAppCommand(
    val appId: Expr<String>?,
    override val common: CommonKeys,
    override val at: SourceRange,
) : DeviceCommand {
    override val name: String get() = "launchApp"
}

/**
 * `takeScreenshot`: saves what is on screen as an artifact.
 *
 * @property fileName the artifact's name, without an extension.
 */
internal data class TakeScreenshotCommand(
    val fileName: Expr<String>,
    override val common: CommonKeys,
    override val at: SourceRange,
) : DeviceCommand {
    override val name: String get() = "takeScreenshot"
}
