package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import maestro.cli.App
import org.junit.jupiter.api.Test
import picocli.CommandLine
import java.lang.reflect.Modifier

/**
 * picocli injects values into command fields reflectively. A Kotlin `val` compiles to a final
 * field, so that injection mutates a final field, which JDK 26 reports on every run:
 *
 * ```
 * WARNING: Final field parent in class maestro.cli.command.TestCommand has been mutated
 * reflectively by class picocli.CommandLine$Model$FieldBinding
 * ```
 *
 * Declaring the injected properties as `var` keeps the field non-final and avoids the warning.
 * The `--enable-final-field-mutation=ALL-UNNAMED` JVM flag would also silence it, but it does not
 * exist before JDK 24 and the CLI supports JDK 17+, so it cannot be set from the launcher.
 */
class PicocliFieldBindingTest {

    @Test
    fun `picocli never binds into a final field`() {
        val commandClasses = commandClasses()

        // Guards the test itself: an empty or tiny set would make the assertion below vacuous.
        assertThat(commandClasses.size).isGreaterThan(10)

        val finalBoundFields = commandClasses
            .flatMap { clazz -> clazz.declaredFields.map { field -> clazz to field } }
            .filter { (_, field) -> field.annotations.any { isPicocliAnnotation(it) } }
            .filter { (_, field) -> Modifier.isFinal(field.modifiers) }
            .map { (clazz, field) -> "${clazz.simpleName}.${field.name}" }

        assertThat(finalBoundFields).isEmpty()
    }

    private fun isPicocliAnnotation(annotation: Annotation): Boolean =
        annotation.annotationClass.java.name.startsWith("picocli.")

    /** Every command reachable from [App] through `@Command(subcommands = ...)`. */
    private fun commandClasses(): Set<Class<*>> {
        val visited = mutableSetOf<Class<*>>()
        val pending = ArrayDeque(listOf<Class<*>>(App::class.java))

        while (pending.isNotEmpty()) {
            val clazz = pending.removeFirst()
            if (!visited.add(clazz)) continue

            val command = clazz.getAnnotation(CommandLine.Command::class.java) ?: continue
            pending.addAll(command.subcommands.map { it.java })
        }

        return visited
    }
}
