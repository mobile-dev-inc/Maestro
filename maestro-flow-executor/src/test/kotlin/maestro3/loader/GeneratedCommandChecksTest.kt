package maestro.flowexecutor.maestro3.loader

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.behavior.Ended
import maestro.flowexecutor.maestro3.behavior.FakeDevice
import maestro.flowexecutor.maestro3.behavior.execute
import maestro.flowexecutor.maestro3.behavior.load
import maestro.flowexecutor.maestro3.commands.AssertNotVisibleStep
import maestro.flowexecutor.maestro3.commands.AssertVisibleStep
import maestro.flowexecutor.maestro3.commands.BoolType
import maestro.flowexecutor.maestro3.commands.CommonKeys
import maestro.flowexecutor.maestro3.commands.Condition
import maestro.flowexecutor.maestro3.commands.Element
import maestro.flowexecutor.maestro3.commands.ElementOrPoint
import maestro.flowexecutor.maestro3.commands.ElementSelector
import maestro.flowexecutor.maestro3.commands.Expr
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.Maestro3DiagnosticCodes.KEY_NOT_BUILT
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.VALUE_INVALID
import maestro.flowexecutor.maestro3.commands.MillisType
import maestro.flowexecutor.maestro3.commands.NamedType
import maestro.flowexecutor.maestro3.commands.NonBlankTextType
import maestro.flowexecutor.maestro3.commands.PercentType
import maestro.flowexecutor.maestro3.commands.Point
import maestro.flowexecutor.maestro3.commands.PointType
import maestro.flowexecutor.maestro3.commands.TextType
import maestro.flowexecutor.maestro3.commands.ValueType
import maestro.flowexecutor.maestro3.commands.WholeNumberType
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.fail
import org.snakeyaml.engine.v2.api.Dump
import org.snakeyaml.engine.v2.api.DumpSettings
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.common.FlowStyle
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

/**
 * The checks every command gets without a case written for it, generated from the command classes and the key
 * declarations in [CommandSpecs]. A command added later is checked as soon as it has a class.
 *
 * A check is made for every place a command can hold a script. The places are read from the command's class:
 *
 * - each `Expr` property, and each one of the element, the point and the common keys it holds, is a key
 *   written beside the command's other keys: `tapOn.timeout`.
 * - each `Expr` property of a condition is written under the condition's key, and an element's under `visible`
 *   and under `notVisible`, each in turn: `runFlow.when.visible.text`, `runFlow.when.notVisible.text`,
 *   `runFlow.when.true`.
 * - a map of `Expr`s, such as `env`, is the key with one entry under it: `runFlow.env`.
 *
 * The name of a key is the one its declaration gives for that property (`Key.field`).
 *
 * Each check is made on the command's own example, with that one place changed:
 *
 * - The example is one command in its long form, as a flow writes it: `- tapOn: { text: Login }`, in block or
 *   flow style.
 * - A key beside the command's other keys is set there. A command takes an element or a point, never both, so
 *   setting a point takes the element's keys out, and setting an element's key takes the point out.
 * - A condition's key replaces the whole condition with one that has that key alone, on an element found by
 *   `text` when the key is not `text` itself.
 * - A file the example names, by a value that ends in `.yaml`, `.yml` or `.js`, is written beside the flow.
 *
 * A command's name is taken from its class: `TapOnCommand` is `tapOn`. A command with no declaration gets one
 * failing check in each family, so a missing declaration is never a family of no checks.
 */
class GeneratedCommandChecksTest {

    @Test
    fun `there is a spec for every command class`() {
        assertThat(CommandSpecs.all.map { it.name }).containsExactlyElementsIn(commandNames)
    }

    /**
     * The script gives text that fits the key: `"2"` for a number, `"true"` for a boolean. The flow loads, and
     * executed, no step ends with a value that did not fit. A loop in the example ends, because the device stops
     * seeing any element after its first look.
     */
    @TestFactory
    fun `every place a script can be written accepts one`(): List<DynamicTest> = forEveryPlace("accepts \${...}") { spec, place ->
        val flow = flowOf(spec, fitting(place.key.type)) { keys -> mark(keys, spec, place) }
        val looks = AtomicInteger()
        val device = FakeDevice { step ->
            val isALook = step is AssertVisibleStep || step is AssertNotVisibleStep
            if (isALook && looks.incrementAndGet() > 1) StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")) else StepOutcome.Passed
        }

        assertWithMessage(flow).that(load(flow, filesNamedIn(spec)).map { it.message }).isEmpty()
        val execution = execute(flow, device, filesNamedIn(spec))

        assertWithMessage(flow).that(execution.steps).isNotEmpty()
        assertWithMessage(flow).that(execution.steps.filter { it.failureCode == VALUE_INVALID }).isEmpty()
    }

    /** The script gives a value of a kind the key does not take: a number for a boolean, a boolean for any other. */
    @TestFactory
    fun `every place a script can be written goes through the conversion table`(): List<DynamicTest> =
        forEveryPlace("goes through the conversion table") { spec, place ->
            val flow = flowOf(spec, ofTheWrongKind(place.key.type)) { keys -> mark(keys, spec, place) }
            val device = FakeDevice()

            val execution = execute(flow, device, filesNamedIn(spec))

            val ended = execution.steps.map { it.outcome to it.failureCode }
            assertWithMessage(flow).that(ended).containsExactly(Ended.Failed to VALUE_INVALID)
            assertWithMessage(flow).that(device.steps).isEmpty()
        }

    @TestFactory
    fun `every command rejects an unknown key`(): List<DynamicTest> = commandClasses.keys.map { command ->
        dynamicTest("$command rejects an unknown key") {
            val flow = flowOf(specOf(command)) { keys -> keys["colour"] = "red" }

            val problems = load(flow, filesNamedIn(specOf(command))).map { it.message }

            assertWithMessage(flow).that(problems).hasSize(1)
            assertThat(problems.single()).contains("colour")
        }
    }

    /**
     * A key a command declares and never reads would be refused as one the command does not have. The value
     * written is not one every key takes, so other diagnostics are expected and are not looked at.
     */
    @TestFactory
    fun `every command reads every key it declares`(): List<DynamicTest> = commandClasses.keys.map { command ->
        dynamicTest("$command reads every key it declares") {
            val spec = specOf(command)
            val nested = spec.keys.flatMap { key ->
                val inside = key.inside?.keys.orEmpty()
                val deeper = inside.flatMap { under ->
                    val deepest = under.inside?.keys.orEmpty()
                    deepest.map { mapOf(key.name to mapOf(under.name to mapOf(it.name to "1"))) }
                }
                inside.map { mapOf(key.name to mapOf(written(it.name) to "1")) } + deeper
            }
            val written = spec.keys.map { mapOf(it.name to "1") } + nested

            assertThat(spec.keys).isNotEmpty()
            written.forEach { keys ->
                val flow = flowOf(spec) {
                    it.clear()
                    it.putAll(keys)
                }

                val unread = load(flow, filesNamedIn(spec)).map { it.message }.filter { " has no `" in it }

                assertWithMessage(flow).that(unread).isEmpty()
            }
        }
    }

    @TestFactory
    fun `every command says label is now description`(): List<DynamicTest> = commandClasses.keys.map { command ->
        dynamicTest("$command says label is now description") {
            val flow = flowOf(specOf(command)) { keys -> keys["label"] = "the step" }

            val problems = load(flow, filesNamedIn(specOf(command))).map { it.message }

            assertWithMessage(flow).that(problems).hasSize(1)
            assertSays(problems.single(), "label")
            assertSays(problems.single(), "is now")
            assertSays(problems.single(), "description")
        }
    }

    /** A selector is written under `tapOn` and `assertVisible`, and under `visible` and `notVisible` of every condition. */
    @TestFactory
    fun `every place a selector is written says which of its 2_x keys are removed`(): List<DynamicTest> =
        forEverySelector("says each removed selector key is removed") { spec, selector ->
            REMOVED_SELECTOR_KEYS.forEach { key ->
                val flow = flowOf(spec) { keys -> writeBeside(keys, selector, key) }

                val problems = load(flow, filesNamedIn(spec)).map { it.message }

                assertWithMessage(flow).that(problems).hasSize(1)
                assertSays(problems.single(), key)
                assertSays(problems.single(), "removed")
            }
        }

    @TestFactory
    fun `every place a selector is written says which selector keys are not built`(): List<DynamicTest> =
        forEverySelector("says each selector key that is not built is not built yet") { spec, selector ->
            NOT_BUILT_SELECTOR_KEYS.forEach { key ->
                val flow = flowOf(spec) { keys -> writeBeside(keys, selector, key) }

                val problems = load(flow, filesNamedIn(spec))

                assertWithMessage(flow).that(problems.map { it.code }).containsExactly(KEY_NOT_BUILT)
                assertSays(problems.single().message, key)
                assertSays(problems.single().message, "not built yet")
            }
        }

    /** A command that takes no element says so of every key of an element that it does not have itself. */
    @TestFactory
    fun `every command that takes no element says so of an element's keys`(): List<DynamicTest> {
        val withAnElement = selectorPlaces().filter { (_, place) -> place.path.isEmpty() }.map { (spec, _) -> spec.name }
        return commandClasses.keys.filterNot { it in withAnElement }.map { command ->
            dynamicTest("$command takes no element") {
                val spec = specOf(command)
                (ELEMENT_KEYS - spec.keys.map { it.name }.toSet()).forEach { key ->
                    val flow = flowOf(spec) { keys -> keys[key] = "1" }

                    val problems = load(flow, filesNamedIn(spec)).map { it.message }

                    assertWithMessage(flow).that(problems).hasSize(1)
                    assertSays(problems.single(), command)
                    assertSays(problems.single(), "no element")
                    assertSays(problems.single(), key)
                }
            }
        }
    }

    /**
     * One place a command's YAML can hold a script.
     *
     * @property path the keys it is under, from the command's own keys: empty, `[when, visible]`, `[when]`.
     * @property key the declaration of the key itself.
     * @property entries whether the key holds a map whose values are the scripts, as `env` does.
     * @property inSelector whether the key is one of those that say which element.
     */
    private class Place(val path: List<String>, val key: Key, val entries: Boolean, val inSelector: Boolean = false) {
        val name: String = (path + key.name).joinToString(".")
    }

    /** Every place a selector is written, by the place of its `text` key. */
    private fun selectorPlaces(): List<Pair<CommandSpec, Place>> = commandClasses.flatMap { (command, type) ->
        val spec = specOf(command)
        placesOf(spec, type).filter { it.inSelector && it.key.name == "text" }.map { spec to it }
    }

    private fun forEverySelector(check: String, body: (CommandSpec, Place) -> Unit): List<DynamicTest> =
        selectorPlaces().map { (spec, place) ->
            dynamicTest("${(listOf(spec.name) + place.path).joinToString(".")} $check") { body(spec, place) }
        }

    /** Writes [key] beside the selector at [selector], which is found by `text`. */
    private fun writeBeside(keys: MutableMap<Any?, Any?>, selector: Place, key: String) {
        if (selector.path.isEmpty()) {
            keys["text"] = "Sample"
            keys[key] = "1"
        } else {
            replace(keys, selector.path.first(), linkedMapOf(selector.path.last() to linkedMapOf("text" to "Sample", key to "1")))
        }
    }

    /** Holds [message] to [words], ignoring case and backticks. */
    private fun assertSays(message: String, words: String) {
        val plain = { text: String -> text.replace("`", "").lowercase() }
        assertWithMessage("the message: %s", message).that(plain(message)).contains(plain(words))
    }

    private fun forEveryPlace(check: String, body: (CommandSpec, Place) -> Unit): List<DynamicTest> =
        commandClasses.flatMap { (command, type) ->
            val spec = CommandSpecs.all.singleOrNull { it.name == command }
            val places = spec?.let { runCatching { placesOf(it, type) } }
            when {
                spec == null -> listOf(dynamicTest("$command $check") { fail(noSpecFor(command)) })
                places?.isSuccess != true -> listOf(dynamicTest("$command $check") { places?.getOrThrow() })
                else -> places.getOrThrow().map { place -> dynamicTest("$command.${place.name} $check") { body(spec, place) } }
            }
        }

    private fun noSpecFor(command: String) = "there is no CommandSpec for `$command`, so no key of it can be checked"

    /** Every place [type], or what it holds, has an `Expr`. Every command has at least `optional`. */
    private fun placesOf(keys: KeySet, type: KClass<*>, path: List<String> = emptyList()): List<Place> =
        type.primaryConstructor?.parameters.orEmpty().flatMap { property ->
            val field = property.name.orEmpty()
            val holder = property.type.classifier as? KClass<*>
            when {
                holder == Expr::class -> listOf(Place(path, keyFor(keys, field), entries = false, inSelector = type == ElementSelector::class))
                holder == Map::class -> listOf(Place(path, keyFor(keys, field), entries = true))
                holder == Condition::class || holder == Element::class && type == Condition::class -> {
                    val key = keyFor(keys, field)
                    placesOf(key.inside ?: throw AssertionError("`${key.name}` has to declare the keys written under it"), holder, path + key.name)
                }
                holder == ElementOrPoint::class -> leaves(holder).flatMap { placesOf(keys, it, path) }
                holder != null && holder in HOLDERS -> placesOf(keys, holder, path)
                else -> emptyList()
            }
        }

    /** The one key among [keys] that fills the property [field]. */
    private fun keyFor(keys: KeySet, field: String): Key =
        keys.keys.singleOrNull { it.field.name == field }
            ?: throw AssertionError("one key has to be declared for the property `$field`, and ${keys.keys.count { it.field.name == field }} are")

    private fun specOf(command: String): CommandSpec =
        CommandSpecs.all.singleOrNull { it.name == command } ?: fail("there is no CommandSpec for `$command`")

    /**
     * The flow that is [spec]'s example, with the command's keys as [change] leaves them. It is written in block
     * style. Where [change] left the mark, [script] is written, bare as a flow writes one: `timeout: ${"2"}`. The
     * YAML writer would quote it.
     */
    private fun flowOf(spec: CommandSpec, script: String = "", change: (MutableMap<Any?, Any?>) -> Unit): String {
        val keys = keysOf(spec)
        change(keys)
        val blockStyle = Dump(DumpSettings.builder().setDefaultFlowStyle(FlowStyle.BLOCK).build())
        val command = blockStyle.dumpToString(listOf(mapOf(spec.name to keys)))
        return "appId: com.example\n---\n" + command.replace(SCRIPT_GOES_HERE, script)
    }

    /** The keys of the command in [spec]'s example, as a copy that can be changed, maps inside it included. */
    private fun keysOf(spec: CommandSpec): MutableMap<Any?, Any?> {
        val example = Load(LoadSettings.builder().build()).loadFromString(spec.example)
        val command = (if (example is List<*>) example.singleOrNull() else example) as? Map<*, *>
        val keys = command?.get(spec.name) as? Map<*, *>
            ?: fail("the example of `${spec.name}` has to be that one command in its long form, and is: ${spec.example}")
        return copyOf(keys)
    }

    private fun copyOf(map: Map<*, *>): MutableMap<Any?, Any?> =
        map.entries.associateTo(LinkedHashMap()) { (key, value) -> key to if (value is Map<*, *>) copyOf(value) else value }

    /** Puts the mark at [place] in [keys], for [flowOf] to write a script there. */
    private fun mark(keys: MutableMap<Any?, Any?>, spec: CommandSpec, place: Place) {
        val value: Any = if (place.entries) mapOf("V" to SCRIPT_GOES_HERE) else SCRIPT_GOES_HERE
        val key = place.key
        when (place.path.size) {
            0 -> {
                val excluded = spec.keys.filter { other ->
                    if (key.type === PointType) ofAnElement(spec, other) else ofAnElement(spec, key) && other.type === PointType
                }
                excluded.forEach { keys.remove(it.name) }
                remove(keys, key.name)
                keys[written(key.name)] = value
            }
            1 -> replace(keys, place.path.single(), linkedMapOf(written(key.name) to value))
            else -> {
                val element = if (key.name == "text") linkedMapOf<Any?, Any?>("text" to value) else linkedMapOf("text" to "Sample", key.name to value)
                replace(keys, place.path.first(), linkedMapOf(place.path.last() to element))
            }
        }
    }

    private fun replace(keys: MutableMap<Any?, Any?>, name: String, value: Any) {
        remove(keys, name)
        keys[written(name)] = value
    }

    /** A key is known by its text, because YAML reads the key `true` as a boolean. */
    private fun remove(keys: MutableMap<Any?, Any?>, name: String) {
        keys.keys.filter { it.toString() == name }.forEach { keys.remove(it) }
    }

    /** The key as the YAML writer has to be given it, so that `true` is written bare and not as the text. */
    private fun written(name: String): Any = if (name == "true") true else name

    private fun ofAnElement(spec: CommandSpec, key: Key): Boolean = spec.elementKeys != null && key.name in ELEMENT_KEYS

    /** A script that gives text the type takes. A key with no type holds text, as the values of `env` are. */
    private fun fitting(type: ValueType<*>?): String = when (type) {
        is MillisType, is WholeNumberType -> "\${\"2\"}"
        is BoolType -> "\${\"true\"}"
        is PercentType -> "\${\"50%\"}"
        is PointType -> "\${[\"50%\", \"50%\"]}"
        is NamedType<*> -> "\${\"${type.names.first()}\"}"
        is TextType, is NonBlankTextType, null -> "\${\"A\"}"
    }

    /** A script that gives a value no row of the conversion table lets the type take. */
    private fun ofTheWrongKind(type: ValueType<*>?): String = if (type is BoolType) "\${1}" else "\${true}"

    /** A file for every file name in [spec]'s example: a subflow of one command, or a script that touches nothing. */
    private fun filesNamedIn(spec: CommandSpec): Map<String, String> =
        textsIn(keysOf(spec)).mapNotNull { text ->
            when (text.substringAfterLast('.', "")) {
                "yaml", "yml" -> text to "- tapOn: Inside"
                "js" -> text to "output.example = 1"
                else -> null
            }
        }.toMap()

    private fun textsIn(value: Any?): List<String> = when (value) {
        is String -> listOf(value)
        is Map<*, *> -> value.values.flatMap(::textsIn)
        is List<*> -> value.flatMap(::textsIn)
        else -> emptyList()
    }

    private companion object {
        /** Where a script is to be written, in what the YAML writer is given. */
        const val SCRIPT_GOES_HERE = "SCRIPT_GOES_HERE"

        /** What the syntax doc's "Elements and points" lists under "Removed in 3.0", but `label`, which every command had. */
        val REMOVED_SELECTOR_KEYS = listOf(
            "checked", "focused", "traits", "width", "height", "tolerance", "start", "end", "waitUntilVisible",
            "waitToSettleTimeoutMs", "delay", "retryTapIfNoChange", "css",
        )

        /** What the syntax doc gives a selector that the spike has not built. */
        val NOT_BUILT_SELECTOR_KEYS = listOf(
            "below", "above", "leftOf", "rightOf", "childOf", "containsChild", "containsDescendants", "index", "enabled", "selected",
        )

        /** The keys of an element: which one, and how to wait for it. */
        val ELEMENT_KEYS = listOf("text", "visibleText", "accessibilityLabel", "placeholder", "id", "timeout", "stable")

        /** The classes an `Expr` is reached through, beside a command's other keys. */
        val HOLDERS: List<KClass<*>> = listOf(
            Element::class,
            ElementSelector::class,
            Point::class,
            CommonKeys::class,
            ElementOrPoint.OnElement::class,
            ElementOrPoint.AtPoint::class,
        )

        /** Every command class, by the command's name. */
        val commandClasses: Map<String, KClass<*>> = leaves(FlowCommand::class).associateBy { type ->
            type.simpleName.orEmpty().removeSuffix("Command").replaceFirstChar { it.lowercase() }
        }

        val commandNames: List<String> = commandClasses.keys.toList()

        fun leaves(type: KClass<*>): List<KClass<*>> = if (type.isSealed) type.sealedSubclasses.flatMap(::leaves) else listOf(type)
    }
}
