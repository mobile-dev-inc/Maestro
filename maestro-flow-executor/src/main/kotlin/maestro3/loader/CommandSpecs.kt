package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.maestro3.commands.ValueType

/** What a key belongs to, which decides where it may be written. */
internal enum class KeyOwner { Selector, Element, Command, EveryCommand }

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
 * @property removedKeys each key the command had in 2.x and has no more, with what to use in its place.
 */
internal class CommandSpec(
    val name: String,
    val keys: List<KeySpec>,
    val mainArgument: String?,
    val example: String,
    val removedKeys: Map<String, String>,
)

/**
 * Every command the loader knows, and the names it knows only to say why they do not load.
 *
 * Not built yet: every collection is empty.
 */
internal object CommandSpecs {
    /** The commands that load. */
    val all: List<CommandSpec> = emptyList()

    /** Each command 2.x had and 3.0 has not, with what to use in its place. */
    val removedCommands: Map<String, String> = mapOf("extendedWaitUntil" to "use `assertVisible` with a `timeout`")

    /** The commands of 3.0 that are not built yet. */
    val notBuilt: Set<String> = setOf(
        "doubleTapOn", "longPressOn", "eraseText", "copyTextFrom", "assertNotVisible", "wait", "swipe", "drag",
        "swipeUntilVisible", "clearState", "clearKeychain", "setPermissions", "addFile", "addMedia", "travel",
        "setLocation",
    )

    /** The keys that are not built yet, by command. */
    val notBuiltKeys: Map<String, Set<String>> = emptyMap()
}
