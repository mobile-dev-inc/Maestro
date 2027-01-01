package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.maestro3.commands.AssertVisibleCommand
import maestro.flowexecutor.maestro3.commands.BoolType
import maestro.flowexecutor.maestro3.commands.Defaults
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.InputTextCommand
import maestro.flowexecutor.maestro3.commands.LaunchAppCommand
import maestro.flowexecutor.maestro3.commands.MillisType
import maestro.flowexecutor.maestro3.commands.NonBlankTextType
import maestro.flowexecutor.maestro3.commands.PointType
import maestro.flowexecutor.maestro3.commands.TakeScreenshotCommand
import maestro.flowexecutor.maestro3.commands.TapOnCommand
import maestro.flowexecutor.maestro3.commands.TextType
import maestro.flowexecutor.maestro3.commands.ValueType

/** What a key belongs to, which decides where it may be written. */
internal enum class KeyOwner { Selector, Element, Command, EveryCommand, Header }

/**
 * One key a command takes.
 *
 * @property name the key as a flow writes it.
 * @property type what the key's value has to be, or null when the key holds something other than one value,
 * such as a list of commands.
 * @property field the property of the command's class that the key fills.
 */
internal class KeySpec(val name: String, val type: ValueType<*>?, val owner: KeyOwner, val field: String)

/**
 * What the loader knows about one command: its keys, and what to say about the ones it no longer has.
 *
 * @property name the command as a flow writes it.
 * @property mainArgument the key a bare value stands for, as in `tapOn: Login`, or null when the command has no
 * shorthand.
 * @property example the command written out in YAML, which the generated checks load.
 * @property removedKeys each key the command had in 2.x and has no more, with what the problem says of it:
 * `label` "is now `description`".
 * @property build makes the command from its keys, through the shared field decoders, or gives null when a
 * key it cannot do without has a problem. It reads every key the command takes, whatever it finds.
 */
internal class CommandSpec(
    val name: String,
    val keys: List<KeySpec>,
    val mainArgument: String?,
    val example: String,
    val removedKeys: Map<String, String>,
    val build: (FieldDecoders) -> FlowCommand?,
)

private val SELECTOR_KEYS: List<KeySpec> = listOf("text", "visibleText", "accessibilityLabel", "placeholder", "id")
    .map { KeySpec(it, TextType, KeyOwner.Selector, it) }

private val ELEMENT_KEYS: List<KeySpec> = SELECTOR_KEYS + listOf(
    KeySpec("timeout", MillisType, KeyOwner.Element, "timeout"),
    KeySpec("stable", BoolType, KeyOwner.Element, "stable"),
)

private val EVERY_COMMAND_KEYS: List<KeySpec> = listOf(
    KeySpec("optional", BoolType, KeyOwner.EveryCommand, "optional"),
    KeySpec("description", TextType, KeyOwner.EveryCommand, "description"),
)

private val REMOVED_EVERYWHERE: Map<String, String> = mapOf("label" to "is now `description`")

private val TAP_ON = CommandSpec(
    name = "tapOn",
    keys = ELEMENT_KEYS + KeySpec("point", PointType, KeyOwner.Command, "at") + EVERY_COMMAND_KEYS,
    mainArgument = "text",
    example = "- tapOn: { text: Login }",
    removedKeys = REMOVED_EVERYWHERE + mapOf(
        "retryTapIfNoChange" to "is removed: a tap taps once",
        "waitToSettleTimeoutMs" to "is removed: nothing waits for the whole screen",
        "delay" to "is removed: use a wait step",
    ),
    build = { keys ->
        val target = keys.elementOrPoint()
        val common = keys.common()
        target?.let { TapOnCommand(it, common, keys.range) }
    },
)

private val ASSERT_VISIBLE = CommandSpec(
    name = "assertVisible",
    keys = ELEMENT_KEYS + EVERY_COMMAND_KEYS,
    mainArgument = "text",
    example = "- assertVisible: { text: Welcome }",
    removedKeys = REMOVED_EVERYWHERE,
    build = { keys ->
        val element = keys.element(Defaults.ELEMENT_TIMEOUT_MS, Defaults.ELEMENT_STABLE)
        val common = keys.common()
        element?.let { AssertVisibleCommand(it, common, keys.range) }
    },
)

private val INPUT_TEXT = CommandSpec(
    name = "inputText",
    keys = listOf(KeySpec("text", TextType, KeyOwner.Command, "text")) + EVERY_COMMAND_KEYS,
    mainArgument = "text",
    example = "- inputText: { text: hello }",
    removedKeys = REMOVED_EVERYWHERE + mapOf("id" to "is not a key of `inputText`, which types into the focused field and takes no element"),
    build = { keys ->
        val text = keys.requiredText("text")
        val common = keys.common()
        text?.let { InputTextCommand(it, common, keys.range) }
    },
)

private val LAUNCH_APP = CommandSpec(
    name = "launchApp",
    keys = listOf(KeySpec("appId", NonBlankTextType, KeyOwner.Command, "appId")) + EVERY_COMMAND_KEYS,
    mainArgument = "appId",
    example = "- launchApp: { appId: com.example }",
    removedKeys = REMOVED_EVERYWHERE,
    build = { keys -> LaunchAppCommand(keys.typed("appId", NonBlankTextType), keys.common(), keys.range) },
)

private val TAKE_SCREENSHOT = CommandSpec(
    name = "takeScreenshot",
    keys = listOf(KeySpec("name", TextType, KeyOwner.Command, "fileName")) + EVERY_COMMAND_KEYS,
    mainArgument = "name",
    example = "- takeScreenshot: { name: home }",
    removedKeys = REMOVED_EVERYWHERE,
    build = { keys ->
        val fileName = keys.requiredText("name")
        val common = keys.common()
        fileName?.let { TakeScreenshotCommand(it, common, keys.range) }
    },
)

/** Every command the loader knows, and the names it knows only to say why they do not load. */
internal object CommandSpecs {
    /** The name [notBuiltKeys] lists the keys under that every selector will take. */
    const val EVERY_SELECTOR = "selector"

    /** The commands that load. */
    val all: List<CommandSpec> = listOf(TAP_ON, ASSERT_VISIBLE, INPUT_TEXT, LAUNCH_APP, TAKE_SCREENSHOT)

    /** The keys of a flow's header. */
    val header: List<KeySpec> = listOf(
        KeySpec("appId", NonBlankTextType, KeyOwner.Header, "appId"),
        KeySpec("name", null, KeyOwner.Header, "name"),
        KeySpec("tags", null, KeyOwner.Header, "tags"),
        KeySpec("env", null, KeyOwner.Header, "env"),
        KeySpec("onFlowStart", null, KeyOwner.Header, "onFlowStart"),
        KeySpec("onFlowComplete", null, KeyOwner.Header, "onFlowComplete"),
    )

    /** Each command 2.x had and 3.0 has not, with what to use in its place. */
    val removedCommands: Map<String, String> = mapOf("extendedWaitUntil" to "use `assertVisible` with a `timeout`")

    /** The commands of 3.0 that are not built yet. */
    val notBuilt: Set<String> = setOf(
        "doubleTapOn", "longPressOn", "eraseText", "copyTextFrom", "assertNotVisible", "wait", "swipe", "drag",
        "swipeUntilVisible", "clearState", "clearKeychain", "setPermissions", "addFile", "addMedia", "travel",
        "setLocation",
    )

    /** The keys of 3.0 that are not built yet, by command, with those of every selector under [EVERY_SELECTOR]. */
    val notBuiltKeys: Map<String, Set<String>> = mapOf(
        "launchApp" to setOf("clearState", "clearKeychain", "permissions", "arguments", "stopApp"),
        "tapOn" to setOf("repeat"),
        EVERY_SELECTOR to setOf(
            "below", "above", "leftOf", "rightOf", "childOf", "containsChild", "containsDescendants", "index", "enabled", "selected",
        ),
    )
}
