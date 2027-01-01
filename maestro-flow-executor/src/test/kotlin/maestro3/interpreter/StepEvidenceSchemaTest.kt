package maestro.flowexecutor.maestro3.interpreter

import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
import org.junit.jupiter.api.Test
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor

/**
 * Pins the evidence types and the failure codes that are local to Maestro 3 until the contract has them. They
 * are rendered as text by reflection and compared to a golden file, in the format of the contract's own golden
 * file, so a change to one is a deliberate edit of that file.
 */
class StepEvidenceSchemaTest {

    @Test
    fun `the local evidence types match the golden file`() {
        val golden = javaClass.getResource("/$GOLDEN_FILE")
        assertWithMessage("the golden file is missing: src/test/resources/$GOLDEN_FILE").that(golden).isNotNull()
        val rendered = renderSchema()

        assertWithMessage(
            "The evidence types or the local failure codes are not what the golden file says. They are now:\n\n$rendered\n" +
                "If this change is intended, update src/test/resources/$GOLDEN_FILE.",
        ).that(rendered).isEqualTo(checkNotNull(golden).readText())
    }

    /**
     * The golden file renders a class from its primary constructor. A property declared in a class's body, or a
     * function named like a getter, would be part of what a client sees and not of the golden file, so an
     * evidence type has neither. What the compiler writes for a data class is left out.
     */
    @Test
    fun `an evidence type has no property outside its primary constructor and declares no function`() {
        val extra = EVIDENCE_TYPES.flatMap { type ->
            val properties = type.memberProperties.map { it.name } - fieldsOf(type).map { it.first }.toSet()
            val functions = type.declaredMemberFunctions.map { it.name }.filterNot { GENERATED_FUNCTION.matches(it) }
            properties.map { "${type.simpleName}.$it" } + functions.map { "${type.simpleName}.$it()" }
        }

        assertWithMessage("Properties outside the primary constructor, and functions, that evidence types declare")
            .that(extra).isEmpty()
    }

    private fun renderSchema(): String {
        val lines = EVIDENCE_TYPES.sortedBy { it.simpleName }.map { type ->
            "${type.simpleName}(${fieldsOf(type).joinToString(", ") { (field, fieldType) -> "$field: ${render(fieldType)}" }})"
        }
        return (lines + "failureCodes: ${localFailureCodes().joinToString(", ")}").joinToString("\n", postfix = "\n")
    }

    private fun render(type: KType): String {
        val name = (type.classifier as KClass<*>).simpleName
        return if (type.isMarkedNullable) "$name?" else "$name"
    }

    /** The primary constructor's parameters, in order. */
    private fun fieldsOf(type: KClass<*>): List<Pair<String, KType>> =
        type.primaryConstructor?.parameters.orEmpty().map { checkNotNull(it.name) to it.type }

    /** The value of every constant of [Maestro3FailureCodes], sorted, because reflection keeps no order. */
    private fun localFailureCodes(): List<String> =
        Maestro3FailureCodes::class.memberProperties.filter { it.isConst }.map { it.getter.call() as String }.sorted()

    private companion object {
        const val GOLDEN_FILE = "maestro3/step-evidence.golden.txt"

        val EVIDENCE_TYPES = listOf(StepEvidence::class, ElementEvidence::class, Bounds::class, Point::class)

        /** The functions the compiler writes for a data class. */
        val GENERATED_FUNCTION = Regex("""copy|equals|hashCode|toString|component\d+""")
    }
}
