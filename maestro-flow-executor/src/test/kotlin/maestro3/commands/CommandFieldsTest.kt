package maestro.flowexecutor.maestro3.commands

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.maestro3.loader.CommandSpecs
import maestro.flowexecutor.maestro3.loader.KeySet
import org.junit.jupiter.api.Test
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.primaryConstructor

/**
 * What a command's class may hold, read from the classes themselves, so a command added later is held to the
 * same rule without a line changed here.
 *
 * A command's name is taken from its class: `TapOnCommand` is `tapOn`.
 */
class CommandFieldsTest {

    /**
     * A guard: it passes from the first commit, because the flow model was declared to this rule. It fails when a
     * command gains a field that is a plain `String`, `Int` or `Path`, which nothing would evaluate.
     */
    @Test
    fun `every field of a command is an Expr, holds Exprs, or is a file fixed at load`() {
        val checked = commandClasses + HOLDERS + leaves(ElementOrPoint::class) + leaves(FlowToRun::class)

        val fields = checked.flatMap { type ->
            constructorFields(type).map { (name, fieldType) -> "${type.simpleName}.$name" to fieldType }
        }
        val neither = fields.filterNot { (_, fieldType) -> mayBeHeld(fieldType) }.map { (field, fieldType) -> "$field: $fieldType" }

        assertThat(fields.map { (field, _) -> field }).containsAtLeast("TapOnCommand.target", "Element.timeout", "CommonKeys.optional")
        assertThat(neither).isEmpty()
    }

    /**
     * A map of `Expr`s, such as `env`, holds scripts too. Its key has no one value type, so it is looked for among
     * all of the command's keys.
     */
    @Test
    fun `every Expr field of every command has a declared key`() {
        val exprFields = commandClasses.associate { commandName(it) to exprFieldsOf(it) }
        val mapsOfExprs = commandClasses.flatMap { type -> mapFieldsOf(type).map { "${commandName(type)}.$it" } }

        val declared = CommandSpecs.all.associate { spec -> spec.name to typedFieldsOf(spec) }
        val everyDeclared = CommandSpecs.all.flatMap { spec -> spec.keys.map { "${spec.name}.${it.field.name}" } }

        assertThat(declared).isEqualTo(exprFields)
        assertThat(mapsOfExprs).containsAtLeast("runFlow.env", "runScript.env")
        assertThat(everyDeclared).containsAtLeastElementsIn(mapsOfExprs)
    }

    /**
     * Evidence capture keeps no screen for a step of a command that never touches the device. A command that is
     * added is in neither list until someone says which it is, and this case fails until then.
     */
    @Test
    fun `every command is said to touch the device or never to`() {
        val onTheDevice =
            setOf("tapOn", "assertVisible", "inputText", "launchApp", "takeScreenshot", "runFlow", "repeat", "retry")

        assertThat(COMMANDS_THAT_NEVER_TOUCH_THE_DEVICE).containsExactly("runScript")
        assertThat(onTheDevice.intersect(COMMANDS_THAT_NEVER_TOUCH_THE_DEVICE)).isEmpty()
        assertThat(onTheDevice + COMMANDS_THAT_NEVER_TOUCH_THE_DEVICE)
            .containsExactlyElementsIn(CommandSpecs.all.map { it.name })
    }

    /** The property each key with a value type fills, among [keys] and the keys written under them. */
    private fun typedFieldsOf(keys: KeySet): Set<String> =
        keys.keys.flatMap { key ->
            listOfNotNull(key.field.name.takeIf { key.type != null }) + key.inside?.let(::typedFieldsOf).orEmpty()
        }.toSortedSet()

    /** The name of every `Expr` property of [type], and of what it holds, down to the classes that hold no other. */
    private fun exprFieldsOf(type: KClass<*>): Set<String> =
        constructorFields(type).flatMap { (name, fieldType) ->
            val holder = fieldType.classifier as? KClass<*>
            when {
                holder == Expr::class -> listOf(name)
                holder == ElementOrPoint::class -> leaves(holder).flatMap(::exprFieldsOf)
                holder != null && holder in HOLDERS -> exprFieldsOf(holder)
                else -> emptyList()
            }
        }.toSortedSet()

    /** The name of every property of [type] that is a map whose values are `Expr`s. */
    private fun mapFieldsOf(type: KClass<*>): List<String> =
        constructorFields(type).filter { (_, fieldType) -> fieldType.classifier == Map::class }.map { (name, _) -> name }

    private fun mayBeHeld(type: KType): Boolean {
        val arguments = type.arguments.map { it.type?.classifier }
        return when (type.classifier) {
            Expr::class -> true
            in HOLDERS, ElementOrPoint::class, FlowToRun::class, in FIXED_AT_LOAD -> true
            List::class -> arguments.all { it == FlowCommand::class || it == ElementSelector::class }
            Map::class -> arguments == listOf(String::class, Expr::class)
            else -> false
        }
    }

    private fun constructorFields(type: KClass<*>): List<Pair<String, KType>> =
        type.primaryConstructor?.parameters.orEmpty().map { it.name.orEmpty() to it.type }

    private companion object {
        /** The classes an `Expr` is reached through. */
        val HOLDERS: List<KClass<*>> =
            listOf(Element::class, ElementSelector::class, Point::class, Condition::class, CommonKeys::class)

        /** What the loader fixes and no script can change: a file it has read, and where a command is written. */
        val FIXED_AT_LOAD: List<KClass<*>> = listOf(SubflowRef::class, ScriptFile::class, SourceRange::class)

        val commandClasses: List<KClass<*>> = leaves(FlowCommand::class)

        fun leaves(type: KClass<*>): List<KClass<*>> = if (type.isSealed) type.sealedSubclasses.flatMap(::leaves) else listOf(type)

        fun commandName(type: KClass<*>): String =
            type.simpleName.orEmpty().removeSuffix("Command").replaceFirstChar { it.lowercase() }
    }
}
