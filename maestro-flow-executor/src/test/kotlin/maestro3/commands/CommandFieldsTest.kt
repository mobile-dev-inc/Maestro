package maestro.flowexecutor.maestro3.commands

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.maestro3.loader.CommandSpec
import maestro.flowexecutor.maestro3.loader.CommandSpecs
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

    @Test
    fun `every Expr field of every command has a declared key`() {
        val exprFields = commandClasses.associate { commandName(it) to exprFieldsOf(it) }

        val declared = CommandSpecs.all.associate { spec -> spec.name to typedFieldsOf(spec) }

        assertThat(declared).isEqualTo(exprFields)
    }

    /** The property each key with a value type fills. */
    private fun typedFieldsOf(spec: CommandSpec): Set<String> =
        spec.keys.filter { it.type != null }.map { it.field }.toSortedSet()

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
