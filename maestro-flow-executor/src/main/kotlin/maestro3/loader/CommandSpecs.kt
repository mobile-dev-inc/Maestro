package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.maestro3.commands.AssertVisibleCommand
import maestro.flowexecutor.maestro3.commands.Defaults
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.InputTextCommand
import maestro.flowexecutor.maestro3.commands.LaunchAppCommand
import maestro.flowexecutor.maestro3.commands.NonBlankTextType
import maestro.flowexecutor.maestro3.commands.Point
import maestro.flowexecutor.maestro3.commands.PointType
import maestro.flowexecutor.maestro3.commands.RepeatCommand
import maestro.flowexecutor.maestro3.commands.RetryCommand
import maestro.flowexecutor.maestro3.commands.RunFlowCommand
import maestro.flowexecutor.maestro3.commands.RunScriptCommand
import maestro.flowexecutor.maestro3.commands.TakeScreenshotCommand
import maestro.flowexecutor.maestro3.commands.TapOnCommand
import maestro.flowexecutor.maestro3.commands.TextType
import maestro.flowexecutor.maestro3.commands.WholeNumberType

private object TapOn : CommandSpec("tapOn", example = "- tapOn: { text: Login }") {
    private val element = ElementKeys(this)
    private val point = ValueKey(this, "point", PointType, Point::at)
    private val common = EveryCommandKeys(this)

    init {
        mainArgument = element.selector.text
        listArgument = point
        notBuilt(setOf("repeat"))
    }

    override fun build(keys: FieldDecoders): FlowCommand? {
        val target = keys.elementOrPoint(element, point, ::Point)
        val common = keys.common(common)
        return target?.let { TapOnCommand(it, common, keys.range) }
    }
}

private object AssertVisible : CommandSpec("assertVisible", example = "- assertVisible: { text: Welcome }") {
    private val element = ElementKeys(this)
    private val common = EveryCommandKeys(this)

    init {
        mainArgument = element.selector.text
    }

    override fun build(keys: FieldDecoders): FlowCommand? {
        val element = keys.element(element, Defaults.ELEMENT_TIMEOUT_MS, Defaults.ELEMENT_STABLE)
        val common = keys.common(common)
        return element?.let { AssertVisibleCommand(it, common, keys.range) }
    }
}

private object InputText : CommandSpec("inputText", example = "- inputText: { text: hello }") {
    private val text = TextKey(this, "text", TextType, InputTextCommand::text)
    private val common = EveryCommandKeys(this)

    init {
        mainArgument = text
    }

    override val withoutElement: String get() = "types into the focused field and takes no element"

    override fun build(keys: FieldDecoders): FlowCommand? {
        val text = keys.requiredText(text)
        val common = keys.common(common)
        return text?.let { InputTextCommand(it, common, keys.range) }
    }
}

private object LaunchApp : CommandSpec("launchApp", example = "- launchApp: { appId: com.example }") {
    private val appId = TextKey(this, "appId", NonBlankTextType, LaunchAppCommand::appId)
    private val common = EveryCommandKeys(this)

    init {
        mainArgument = appId
        notBuilt(setOf("clearState", "clearKeychain", "permissions", "arguments", "stopApp"))
    }

    override fun build(keys: FieldDecoders): FlowCommand = LaunchAppCommand(keys.text(appId), keys.common(common), keys.range)
}

private object TakeScreenshot : CommandSpec("takeScreenshot", example = "- takeScreenshot: { name: home }") {
    private val fileName = TextKey(this, "name", TextType, TakeScreenshotCommand::fileName)
    private val common = EveryCommandKeys(this)

    init {
        mainArgument = fileName
    }

    override fun build(keys: FieldDecoders): FlowCommand? {
        val fileName = keys.requiredText(fileName)
        val common = keys.common(common)
        return fileName?.let { TakeScreenshotCommand(it, common, keys.range) }
    }
}

private object RunFlow : CommandSpec("runFlow", example = "- runFlow: { file: login.yaml }") {
    private val file = PathKey(this, "file", RunFlowCommand::flow)
    private val commands = CommandsKey(this, "commands", RunFlowCommand::flow)
    private val whenCondition = ConditionKey(this, "when", RunFlowCommand::whenCondition)
    private val env = VariablesKey(this, "env", RunFlowCommand::env)
    private val common = EveryCommandKeys(this)

    init {
        mainArgument = file
    }

    override fun build(keys: FieldDecoders): FlowCommand? {
        val flow = keys.flowToRun(file, commands)
        val whenCondition = keys.condition(whenCondition)
        val env = keys.variables(env)
        val common = keys.common(common)
        return flow?.let { RunFlowCommand(it, whenCondition, env, common, keys.range) }
    }
}

private object Repeat : CommandSpec("repeat", example = "- repeat: { times: 2, commands: [ { tapOn: Next } ] }") {
    private val times = ValueKey(this, "times", WholeNumberType, RepeatCommand::times)
    private val whileCondition = ConditionKey(this, "while", RepeatCommand::whileCondition)
    private val commands = CommandsKey(this, "commands", RepeatCommand::commands)
    private val common = EveryCommandKeys(this)

    override fun build(keys: FieldDecoders): FlowCommand? {
        val times = keys.typed(times)
        val whileCondition = keys.condition(whileCondition)
        val commands = keys.requiredCommands(commands)
        val common = keys.common(common)
        keys.needsOneOf(this.times, this.whileCondition)
        return commands?.let { RepeatCommand(times, whileCondition, it, common, keys.range) }
    }
}

private object Retry : CommandSpec("retry", example = "- retry: { maxRetries: 1, commands: [ { tapOn: Submit } ] }") {
    private val maxRetries = ValueKey(this, "maxRetries", WholeNumberType, RetryCommand::maxRetries)
    private val commands = CommandsKey(this, "commands", RetryCommand::commands)
    private val common = EveryCommandKeys(this)

    init {
        notBuilt(setOf("file"))
    }

    override fun build(keys: FieldDecoders): FlowCommand? {
        val maxRetries = keys.required(maxRetries)
        val commands = keys.requiredCommands(commands)
        val common = keys.common(common)
        return if (maxRetries != null && commands != null) RetryCommand(maxRetries, commands, common, keys.range) else null
    }
}

private object RunScript : CommandSpec("runScript", example = "- runScript: { file: setup.js }") {
    private val file = PathKey(this, "file", RunScriptCommand::script)
    private val whenCondition = ConditionKey(this, "when", RunScriptCommand::whenCondition)
    private val env = VariablesKey(this, "env", RunScriptCommand::env)
    private val common = EveryCommandKeys(this)

    init {
        mainArgument = file
    }

    override fun build(keys: FieldDecoders): FlowCommand? {
        val script = keys.scriptFile(file)
        val whenCondition = keys.condition(whenCondition)
        val env = keys.variables(env)
        val common = keys.common(common)
        return script?.let { RunScriptCommand(it, whenCondition, env, common, keys.range) }
    }
}

/** Every command the loader knows, and the names it knows only to say why they do not load. */
internal object CommandSpecs {
    /** The commands that load. */
    val all: List<CommandSpec> =
        listOf(RunFlow, Repeat, Retry, RunScript, TapOn, AssertVisible, InputText, LaunchApp, TakeScreenshot)

    /** Each command 2.x had and 3.0 has not, with what to use in its place. */
    val removedCommands: Map<String, String> = mapOf(
        "extendedWaitUntil" to "use `assertVisible` with a `timeout`",
        "scroll" to "use `swipe`, which is what makes a list scroll",
        "scrollUntilVisible" to "it is now `swipeUntilVisible`",
        "waitForAnimationToEnd" to "a command waits for its own element, so name the element that shows the screen is ready",
    )

    /** The commands the syntax doc adds or changes in 3.0 that are not built yet. */
    val notBuilt: Set<String> = setOf(
        "doubleTapOn", "longPressOn", "eraseText", "copyTextFrom", "assertNotVisible", "wait", "swipe", "drag",
        "swipeUntilVisible", "clearState", "clearKeychain", "setPermissions", "addFile", "addMedia", "travel",
        "setLocation",
    )

    /**
     * The commands 3.0 keeps as 2.x has them, none of which is built yet. The syntax doc's "Commands that don't
     * change" says "all other commands stay the same" and does not list them, so this is every command of 2.x
     * that the doc does not mention.
     */
    val unchangedNotBuilt: Set<String> = setOf(
        "back", "pressKey", "hideKeyboard", "pasteText", "setClipboard", "openLink", "stopApp", "killApp", "evalScript",
        "assertTrue", "assertScreenshot", "assertWithAI", "assertNoDefectsWithAI", "extractTextWithAI",
        "inputRandomText", "inputRandomNumber", "inputRandomEmail", "inputRandomPersonName", "inputRandomCityName",
        "inputRandomCountryName", "inputRandomColorName", "setOrientation", "startRecording", "stopRecording",
        "setAirplaneMode", "toggleAirplaneMode", "setDarkMode", "toggleDarkMode", "assertDarkMode", "assertLightMode", "action",
    )
}
