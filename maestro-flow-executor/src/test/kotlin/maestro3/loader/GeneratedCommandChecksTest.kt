package maestro.flowexecutor.maestro3.loader

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.maestro3.behavior.Ended
import maestro.flowexecutor.maestro3.behavior.FakeDevice
import maestro.flowexecutor.maestro3.behavior.execute
import maestro.flowexecutor.maestro3.behavior.load
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.VALUE_INVALID
import maestro.flowexecutor.maestro3.commands.PointType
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
import kotlin.reflect.KClass

/**
 * The checks every command gets without a case written for it, generated from the key declarations in
 * [CommandSpecs]. A command added later is checked as soon as it has a class.
 *
 * Each check is made on the command's own example, with one key changed. How a key is changed:
 *
 * - The example is one command in its long form, as a flow writes it: `- tapOn: { text: Login }`, in block or
 *   flow style.
 * - A key the example writes is changed where it is written, under another key included (a condition's keys,
 *   under `when` or `while`). A key the example does not write is added beside the command's other keys.
 * - A command takes an element or a point, never both. So setting a point takes the element's keys out, and
 *   setting an element's key takes the point out.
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

    @TestFactory
    fun `every typed key accepts a script`(): List<DynamicTest> = forEveryTypedKey("accepts \${...}") { spec, key ->
        val flow = flowOf(spec) { keys -> setToScript(keys, spec, key) }

        assertWithMessage(flow).that(load(flow, filesNamedIn(spec)).map { it.message }).isEmpty()
    }

    /** `X` is not set, so the script gives `undefined`, which no field takes. */
    @TestFactory
    fun `every typed key goes through the conversion table`(): List<DynamicTest> =
        forEveryTypedKey("goes through the conversion table") { spec, key ->
            val flow = flowOf(spec) { keys -> setToScript(keys, spec, key) }
            val device = FakeDevice()

            val execution = execute(flow, device, filesNamedIn(spec))

            val ended = execution.steps.map { it.outcome to it.failureCode }
            assertWithMessage(flow).that(ended).containsExactly(Ended.Failed to VALUE_INVALID)
            assertWithMessage(flow).that(device.steps).isEmpty()
        }

    @TestFactory
    fun `every command rejects an unknown key`(): List<DynamicTest> = commandNames.map { command ->
        dynamicTest("$command rejects an unknown key") {
            val flow = flowOf(specOf(command)) { keys -> keys["colour"] = "red" }

            val problems = load(flow, filesNamedIn(specOf(command))).map { it.message }

            assertWithMessage(flow).that(problems).hasSize(1)
            assertThat(problems.single()).contains("colour")
        }
    }

    private fun forEveryTypedKey(check: String, body: (CommandSpec, KeySpec) -> Unit): List<DynamicTest> = commandNames.flatMap { command ->
        val spec = CommandSpecs.all.singleOrNull { it.name == command }
        val typed = spec?.keys.orEmpty().filter { it.type != null }
        val nothingToCheck = when {
            spec == null -> "there is no CommandSpec for `$command`, so no key of it can be checked"
            typed.isEmpty() -> "`$command` declares no typed key, and every command takes `optional`"
            else -> null
        }
        if (spec == null || nothingToCheck != null) {
            listOf(dynamicTest("$command $check") { fail(nothingToCheck) })
        } else {
            typed.map { key -> dynamicTest("$command.${key.name} $check") { body(spec, key) } }
        }
    }

    private fun specOf(command: String): CommandSpec =
        CommandSpecs.all.singleOrNull { it.name == command } ?: fail("there is no CommandSpec for `$command`")

    /**
     * The flow that is [spec]'s example, with the command's keys as [change] leaves them. It is written in block
     * style, with a script bare as a flow writes one: `timeout: ${X}`.
     */
    private fun flowOf(spec: CommandSpec, change: (MutableMap<Any?, Any?>) -> Unit): String {
        val keys = keysOf(spec)
        change(keys)
        val blockStyle = Dump(DumpSettings.builder().setDefaultFlowStyle(FlowStyle.BLOCK).build())
        val command = blockStyle.dumpToString(listOf(mapOf(spec.name to keys)))
        return "appId: com.example\n---\n" + command.replace("'$SCRIPT'", SCRIPT)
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

    /** Sets [key] to a script where the example writes the key, or beside the command's other keys when it does not. */
    private fun setToScript(keys: MutableMap<Any?, Any?>, spec: CommandSpec, key: KeySpec) {
        val holder = holderOf(keys, key.name)
        if (holder == null) {
            val excluded = spec.keys.filter { other ->
                if (key.type === PointType) ofAnElement(other) else ofAnElement(key) && other.type === PointType
            }
            excluded.forEach { keys.remove(it.name) }
        }
        val written = holder?.keys?.first { it.toString() == key.name } ?: key.name
        (holder ?: keys)[written] = SCRIPT
    }

    private fun ofAnElement(key: KeySpec): Boolean = key.owner == KeyOwner.Selector || key.owner == KeyOwner.Element

    /**
     * The map that writes [name]: [keys] itself, or the first map under one of its keys that does. A key is
     * known by its text, because YAML reads the key `true` as a boolean.
     */
    @Suppress("UNCHECKED_CAST") // Every map inside is one copyOf made.
    private fun holderOf(keys: MutableMap<Any?, Any?>, name: String): MutableMap<Any?, Any?>? =
        if (keys.keys.any { it.toString() == name }) {
            keys
        } else {
            keys.values.filterIsInstance<MutableMap<*, *>>().firstNotNullOfOrNull { holderOf(it as MutableMap<Any?, Any?>, name) }
        }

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
        /** A script that reads a variable nobody sets. */
        const val SCRIPT = "\${X}"

        val commandNames: List<String> = leaves(FlowCommand::class).map { type ->
            type.simpleName.orEmpty().removeSuffix("Command").replaceFirstChar { it.lowercase() }
        }

        fun leaves(type: KClass<*>): List<KClass<*>> = if (type.isSealed) type.sealedSubclasses.flatMap(::leaves) else listOf(type)
    }
}
