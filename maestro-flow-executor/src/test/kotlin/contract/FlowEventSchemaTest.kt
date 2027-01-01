package maestro.flowexecutor.contract

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.utils.artifacts.ArtifactEntry
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind
import maestro.utils.artifacts.ArtifactManifest
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.time.Instant
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor

/**
 * Pins the event schema: the five events and every type they carry. The schema is rendered as text by
 * reflection and compared to a golden file, so a change to it is a deliberate edit of that file.
 *
 * `FlowInfo` and `CommandInfo` are pinned with it. No event carries them, but every `StepStarted` carries a
 * command id, and a command id is made of their field names.
 *
 * The four artifact manifest types are pinned too. They live in `maestro-utils`, and the result and
 * `ArtifactWritten` carry them, so they are part of what a listener receives.
 */
class FlowEventSchemaTest {

    @Test
    fun `event schema matches the golden file`() {
        val golden = checkNotNull(javaClass.getResource("/$GOLDEN_FILE")) { "$GOLDEN_FILE is not on the test classpath" }
            .readText()
        val rendered = renderSchema()

        assertWithMessage(
            "The event schema is not what the golden file says. The schema is now:\n\n$rendered\n" +
                "If this change is intended, update src/test/resources/$GOLDEN_FILE. " +
                "FLOW_EVENT_SCHEMA_VERSION stays 1 until version 1 has been released. " +
                "After that, increase it with every change.",
        ).that(rendered).isEqualTo(golden)
    }

    @Test
    fun `events carry only plain data`() {
        val notPlain = schemaClasses().flatMap { owner ->
            fieldsOf(owner).flatMap { (field, type) ->
                classesIn(type)
                    .filterNot { it in PLAIN_TYPES || it.isSchemaType() }
                    .map { "${owner.simpleName}.$field holds ${it.qualifiedName}" }
            }
        }

        assertWithMessage("An event may hold only contract types, the artifact manifest types and plain values").that(notPlain).isEmpty()
    }

    /**
     * The golden file renders a class from its primary constructor. A property declared in a class's body, or
     * a computed one, would be part of what a client sees and not of the golden file, so there are none. An
     * interface's properties are abstract, and each class that implements it takes them in its constructor.
     */
    @Test
    fun `a schema class has no property outside its primary constructor`() {
        val outside = schemaClasses().filterNot { it.java.isEnum }.flatMap { type ->
            val extra = if (type.java.isInterface) {
                type.declaredMemberProperties.filterNot { it.isAbstract }.map { it.name }
            } else {
                type.memberProperties.map { it.name } - fieldsOf(type).map { it.first }.toSet()
            }
            extra.map { "${type.simpleName}.$it" }
        }

        assertWithMessage("Properties of schema classes that are not primary constructor parameters").that(outside).isEmpty()
    }

    /**
     * A function named like a getter, `getX()` or `isX()`, is a property to a serialiser that reads Java beans,
     * and neither the golden file nor the test above would show it. So a schema class declares no function of
     * its own at all. What the compiler writes for a data class is left out.
     */
    @Test
    fun `a schema class declares no function`() {
        val declared = schemaClasses().flatMap { type ->
            type.declaredMemberFunctions.map {
                it.name
            }.filterNot { GENERATED_FUNCTION.matches(it) }.map { "${type.simpleName}.$it()" }
        }

        assertWithMessage("Functions that schema classes declare").that(declared).isEmpty()
    }

    @Test
    fun `the five events are the schema's roots`() {
        assertThat(FlowEvent::class.sealedSubclasses.map { it.simpleName })
            .containsExactly("FlowStarted", "StepStarted", "StepFinished", "ArtifactWritten", "FlowFinished")
    }

    @Test
    fun `StepFinished has exactly these fields`() {
        assertThat(fieldsOf(StepFinished::class).map { it.first })
            .containsExactly("flowId", "stepId", "outcome", "failure", "consoleOutput", "finishedAt")
            .inOrder()
    }

    @Test
    fun `the list of failure codes holds every code once`() {
        assertThat(FailureCodes.all).containsExactlyElementsIn(constantsOf(FailureCodes))
        assertThat(FailureCodes.all).containsNoDuplicates()
    }

    /**
     * Follows every type a field names that is not a plain value, whatever its package, so a fifth type from
     * outside the contract would be reached and fail this. The golden file cannot show one: its renderer only
     * follows the types it already knows.
     */
    @Test
    fun `the schema holds the four manifest types and nothing else from outside the contract`() {
        val outside = schemaClasses(follow = { it !in PLAIN_TYPES })
            .filterNot { it.java.packageName == FlowEvent::class.java.packageName }

        assertThat(outside).containsExactly(ArtifactManifest::class, ArtifactEntry::class, ArtifactKind::class, ArtifactFormat::class)
    }

    private fun renderSchema(): String {
        val lines = mutableListOf("schemaVersion: $FLOW_EVENT_SCHEMA_VERSION")
        lines += schemaClasses().sortedBy { it.simpleName }.map { render(it) }
        lines += "failureCodes: ${FailureCodes.all.joinToString(", ")}"
        return lines.joinToString("\n", postfix = "\n")
    }

    private fun render(type: KClass<*>): String {
        val name = type.simpleName
        return when {
            type.java.isEnum -> "$name = enum(${type.java.enumConstants.joinToString(", ")})"
            type.isSealed -> "$name = ${type.sealedSubclasses.mapNotNull { it.simpleName }.sorted().joinToString(" | ")}"
            type.objectInstance != null -> "$name"
            else -> "$name(${fieldsOf(type).joinToString(", ") { (field, fieldType) -> "$field: ${render(fieldType)}" }})"
        }
    }

    private fun render(type: KType): String {
        val name = (type.classifier as KClass<*>).simpleName
        val arguments = type.arguments.mapNotNull { it.type }.map { render(it) }
        val rendered = if (arguments.isEmpty()) "$name" else "$name<${arguments.joinToString(", ")}>"
        return if (type.isMarkedNullable) "$rendered?" else rendered
    }

    /** Every schema class the events reach, and every one `FlowInfo` and `CommandInfo` reach. */
    private fun schemaClasses(follow: (KClass<*>) -> Boolean = { it.isSchemaType() }): Set<KClass<*>> {
        val reached = linkedSetOf<KClass<*>>()
        val pending = ArrayDeque<KClass<*>>(FlowEvent::class.sealedSubclasses + FlowInfo::class + CommandInfo::class)
        while (pending.isNotEmpty()) {
            val type = pending.removeFirst()
            if (follow(type) && reached.add(type)) {
                pending.addAll(type.sealedSubclasses)
                pending.addAll(fieldsOf(type).flatMap { (_, fieldType) -> classesIn(fieldType) })
            }
        }
        return reached
    }

    /** The primary constructor's parameters, in order. Empty for an enum, an object or an interface. */
    private fun fieldsOf(type: KClass<*>): List<Pair<String, KType>> {
        if (type.java.isEnum || type.objectInstance != null) return emptyList()
        return type.primaryConstructor?.parameters.orEmpty().map { checkNotNull(it.name) to it.type }
    }

    /** The class a type names, and the classes its type arguments name. */
    private fun classesIn(type: KType): List<KClass<*>> =
        listOf(type.classifier as KClass<*>) + type.arguments.mapNotNull { it.type }.flatMap { classesIn(it) }

    /** A type in the contract's package, or one of the artifact manifest types the contract takes from `maestro-utils`. */
    private fun KClass<*>.isSchemaType() = java.packageName == FlowEvent::class.java.packageName || this in ARTIFACT_TYPES

    private fun <T : Any> constantsOf(holder: T): List<String> =
        holder::class.memberProperties.filter { it.isConst }.map { it.getter.call() as String }

    private companion object {
        const val GOLDEN_FILE = "flow-event-schema.golden.txt"

        val PLAIN_TYPES =
            setOf(String::class, Int::class, Long::class, Boolean::class, List::class, Map::class, Path::class, Instant::class)

        /** The functions the compiler writes for a data class. */
        val GENERATED_FUNCTION = Regex("""copy|equals|hashCode|toString|component\d+""")

        val ARTIFACT_TYPES =
            setOf(ArtifactManifest::class, ArtifactEntry::class, ArtifactKind::class, ArtifactFormat::class)
    }
}
