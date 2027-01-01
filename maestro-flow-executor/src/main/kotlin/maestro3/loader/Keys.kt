package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.maestro3.commands.BoolType
import maestro.flowexecutor.maestro3.commands.CommonKeys
import maestro.flowexecutor.maestro3.commands.Condition
import maestro.flowexecutor.maestro3.commands.Element
import maestro.flowexecutor.maestro3.commands.ElementSelector
import maestro.flowexecutor.maestro3.commands.Expr
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.FlowHeader
import maestro.flowexecutor.maestro3.commands.MillisType
import maestro.flowexecutor.maestro3.commands.NonBlankTextType
import maestro.flowexecutor.maestro3.commands.TextType
import maestro.flowexecutor.maestro3.commands.ValueType
import kotlin.reflect.KProperty1

/**
 * The keys that can be written at one place in a flow: under a command, in the header, under a condition, or
 * under an element of a condition. It is the one list of them. A key is declared by making it, which puts it
 * here, and a field decoder is handed the key itself, so it cannot read a key that is not declared and there
 * is no second list to keep in step.
 *
 * The generated checks, and a schema for an editor, read the same declarations.
 */
internal open class KeySet {
    private val declared = mutableListOf<Key>()
    private val removedKeys = LinkedHashMap<String, String>()
    private val notBuiltKeys = LinkedHashSet<String>()

    /** Every key that can be written here, in the order declared. */
    val keys: List<Key> get() = declared

    /** Each key that was taken here in 2.x and is no more, with what the diagnostic says of it. */
    val removed: Map<String, String> get() = removedKeys

    /** The keys of 3.0 that can be written here and are not built yet. */
    val notBuilt: Set<String> get() = notBuiltKeys

    /** The keys of an element, when an element can be written here. */
    var elementKeys: ElementKeys? = null
        private set

    /** The key a bare value stands for, as in `tapOn: Login`, or null when there is no such shorthand here. */
    var mainArgument: Key? = null
        protected set

    /** The key a bare list stands for, as in `tapOn: ["50%", "50%"]`, or null when no list can be written here. */
    var listArgument: Key? = null
        protected set

    /** Puts [key] among these. Making a key calls it. */
    fun declare(key: Key) {
        declared += key
    }

    /** Says an element can be written here, by [keys]. Declaring an element's keys calls it. */
    fun takesElement(keys: ElementKeys) {
        elementKeys = keys
    }

    /** Adds keys that are no more, each with what the diagnostic says of it. */
    fun removed(keys: Map<String, String>) {
        removedKeys += keys
    }

    /** Adds keys that are not built yet. */
    fun notBuilt(keys: Set<String>) {
        notBuiltKeys += keys
    }
}

/**
 * One key a flow can write, declared once: its name, what its value is, and where the value goes.
 *
 * @param among the keys it is one of.
 * @property name the key as a flow writes it.
 * @property field the property the key fills.
 */
internal sealed class Key(among: KeySet, val name: String, val field: KProperty1<*, *>) {
    init {
        among.declare(this)
    }

    /** What the key's value has to be, or null when the key holds something other than one value. */
    open val type: ValueType<*>? get() = null

    /** The keys written under this one, or null when it holds none. */
    open val inside: KeySet? get() = null
}

/** A key whose value is a literal [T], or one script that gives a [T]. */
internal class ValueKey<T>(among: KeySet, name: String, override val type: ValueType<T>, field: KProperty1<*, Expr<T>?>) :
    Key(among, name, field)

/**
 * A key whose value is text: a literal, one script, or text with scripts inside it. A number or a boolean
 * written for it is the text the flow writes.
 */
internal class TextKey(among: KeySet, name: String, override val type: ValueType<String>, field: KProperty1<*, Expr<String>?>) :
    Key(among, name, field)

/** A key whose value is text kept as written: a script in it is not a script. */
internal class WrittenKey(among: KeySet, name: String, field: KProperty1<*, String?>) : Key(among, name, field)

/** A key whose value is a list of texts, each kept as written. */
internal class WrittenListKey(among: KeySet, name: String, field: KProperty1<*, List<String>>) : Key(among, name, field)

/** A key whose value is the path of a file, read when the flow loads. It is never a script. */
internal class PathKey(among: KeySet, name: String, field: KProperty1<*, *>) : Key(among, name, field)

/** A key whose value is a list of commands. */
internal class CommandsKey(among: KeySet, name: String, field: KProperty1<*, *>) : Key(among, name, field)

/** A key whose value is a map of variable names to text. */
internal class VariablesKey(among: KeySet, name: String, field: KProperty1<*, Map<String, Expr<String>>>) : Key(among, name, field)

/** A key whose value is a condition: `when` and `while`. */
internal class ConditionKey(among: KeySet, name: String, field: KProperty1<*, Condition?>) : Key(among, name, field) {
    override val inside: ConditionKeys get() = ConditionKeys
}

/** A key whose value is an element: `visible` and `notVisible`. */
internal class ElementKey(among: KeySet, name: String, field: KProperty1<*, Element?>) : Key(among, name, field) {
    override val inside: ElementAlone get() = ElementAlone
}

/**
 * The keys that say which element, for every place a selector is written. What 3.0 removed from a selector and
 * what is not built yet are declared with them, so every such place says the same of those keys.
 *
 * @param among the keys of the place the selector is written.
 */
internal class SelectorKeys(among: KeySet) {
    val text = TextKey(among, "text", TextType, ElementSelector::text)
    val visibleText = TextKey(among, "visibleText", TextType, ElementSelector::visibleText)
    val accessibilityLabel = TextKey(among, "accessibilityLabel", TextType, ElementSelector::accessibilityLabel)
    val placeholder = TextKey(among, "placeholder", TextType, ElementSelector::placeholder)
    val id = TextKey(among, "id", TextType, ElementSelector::id)

    /** The five keys, one of which has to be written. */
    val all: List<TextKey> = listOf(text, visibleText, accessibilityLabel, placeholder, id)

    init {
        among.removed(REMOVED)
        among.notBuilt(NOT_BUILT)
    }

    private companion object {
        /**
         * What the syntax doc's "Elements and points" lists as removed in 3.0. In 2.x every place that takes a
         * selector takes all of them. `label` is not here: it was every command's, and is declared with those.
         */
        val REMOVED: Map<String, String> = mapOf(
            "checked" to "is removed: it is not reliable across platforms",
            "focused" to "is removed: it is not reliable across platforms",
            "traits" to "is removed: nothing is known to use it",
            "width" to "is removed: pixel sizes depend on the device",
            "height" to "is removed: pixel sizes depend on the device",
            "tolerance" to "is removed: pixel sizes depend on the device",
            "start" to "is removed: use `drag`",
            "end" to "is removed: use `drag`",
            "waitUntilVisible" to "is removed: every tap waits for its element",
            "waitToSettleTimeoutMs" to "is removed: nothing waits for the whole screen",
            "delay" to "is removed: use a wait step",
            "retryTapIfNoChange" to "is removed: a tap taps once",
            "css" to "is removed: how a flow names an element of a web page is not decided yet",
        )

        /** What 3.0 gives a selector that is not built yet. */
        val NOT_BUILT: Set<String> = setOf(
            "below", "above", "leftOf", "rightOf", "childOf", "containsChild", "containsDescendants", "index", "enabled", "selected",
        )
    }
}

/**
 * The keys of an element: which one, and how to wait for it.
 *
 * @param among the keys of the place the element is written.
 */
internal class ElementKeys(among: KeySet) {
    val selector = SelectorKeys(among)
    val timeout = ValueKey(among, "timeout", MillisType, Element::timeout)
    val stable = ValueKey(among, "stable", BoolType, Element::stable)

    init {
        among.takesElement(this)
    }
}

/**
 * The keys every command takes, and `label`, which every command had.
 *
 * @param among the keys of the command.
 */
internal class EveryCommandKeys(among: KeySet) {
    val optional = ValueKey(among, "optional", BoolType, CommonKeys::optional)
    val description = TextKey(among, "description", TextType, CommonKeys::description)

    init {
        among.removed(mapOf("label" to "is now `description`"))
    }
}

/** What is written under `visible` and `notVisible`: an element, and nothing else. A bare value is its text. */
internal object ElementAlone : KeySet() {
    val element = ElementKeys(this)

    init {
        mainArgument = element.selector.text
    }
}

/** What is written under `when` and `while`. */
internal object ConditionKeys : KeySet() {
    val visible = ElementKey(this, "visible", Condition::visible)
    val notVisible = ElementKey(this, "notVisible", Condition::notVisible)
    val isTrue = ValueKey(this, "true", BoolType, Condition::isTrue)

    init {
        notBuilt(setOf("platform"))
    }
}

/** What is written in a flow's header. */
internal object HeaderKeys : KeySet() {
    val appId = TextKey(this, "appId", NonBlankTextType, FlowHeader::appId)
    val name = WrittenKey(this, "name", FlowHeader::name)
    val tags = WrittenListKey(this, "tags", FlowHeader::tags)
    val env = VariablesKey(this, "env", FlowHeader::env)
    val onFlowStart = CommandsKey(this, "onFlowStart", FlowHeader::onFlowStart)
    val onFlowComplete = CommandsKey(this, "onFlowComplete", FlowHeader::onFlowComplete)
}

/**
 * What the loader knows about one command: the keys written under it, and how the command is made from them.
 *
 * @property name the command as a flow writes it.
 * @property example the command written out in YAML, which the generated checks load.
 */
internal abstract class CommandSpec(val name: String, val example: String) : KeySet() {
    /** What the diagnostic says of the command when a key of an element is written under it and it takes none. */
    open val withoutElement: String get() = "takes no element"

    /**
     * Makes the command from its keys, through the shared field decoders, or gives null when a key it cannot do
     * without has a diagnostic. It reads every key the command declares, whatever it finds.
     */
    abstract fun build(keys: FieldDecoders): FlowCommand?
}
