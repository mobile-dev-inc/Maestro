package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.conformance.Maestro3ConformanceTest
import org.junit.jupiter.api.DynamicContainer
import org.junit.jupiter.api.DynamicNode
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.lang.reflect.Method
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.stream.Stream
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.streams.toList

/**
 * Holds the behaviour catalogue, `BEHAVIOURS.md`, and the test classes to each other, in both directions.
 *
 * What counts as a test: every `@Test` and `@TestFactory` function of every class compiled into a package
 * under `maestro.flowexecutor.maestro3`, and those [Maestro3ConformanceTest] has, which are the ones it takes
 * from the contract's suite. A class is found among the compiled test classes, so a new one is read without
 * being listed anywhere.
 *
 * A class with a test in it that is inside another class, a `@Nested` one for instance, fails both cases: a
 * row could not name it, and skipping it would leave its tests out of the catalogue without a word.
 *
 * A row names a class by its simple name and a case by the function's name. A row whose case starts with
 * `generated:` stands for the cases a `@TestFactory` of its class makes: the words after the row's last
 * `<placeholder>` are how each of those cases' names ends. So `<command>.<key> accepts ${...}` covers
 * `tapOn.timeout accepts ${...}`, and a factory whose cases end another way has no row.
 */
class CatalogueTest {

    @Test
    fun `every case in the catalogue is a test`() {
        val tests = testsByClass()
        val generated = generatedByClass()

        val notATest = rows().mapNotNull { row ->
            when {
                row.testClass !in tests -> "${row.testClass} is not a test class, and the row on line ${row.line} names it"
                row.generatedEnding != null && generated.getValue(row.testClass).none { it.endsWith(row.generatedEnding) } ->
                    "${row.testClass}: no @TestFactory makes a case that ends `${row.generatedEnding}` (line ${row.line})"
                row.generatedEnding == null && row.case !in tests.getValue(row.testClass) ->
                    "${row.testClass}: no @Test is named `${row.case}` (line ${row.line})"
                else -> null
            }
        }

        assertWithMessage("The rows of $CATALOGUE that no test stands behind").that(notATest).isEmpty()
    }

    @Test
    fun `every test is in the catalogue`() {
        val rows = rows()
        val listed = rows.filter { it.generatedEnding == null }.map { it.testClass to it.case }
        val endings = rows.filter { it.generatedEnding != null }.groupBy({ it.testClass }, { it.generatedEnding.orEmpty() })

        val counts = listed.groupingBy { it }.eachCount()
        val twice = counts.filterValues { it > 1 }.keys.map { (testClass, case) -> "$testClass: `$case`" }
        val notListed = testsByClass().flatMap { (testClass, cases) ->
            cases.filterNot { (testClass to it) in listed }.map { "$testClass: `$it`" }
        }
        val generatedNotListed = generatedByClass().flatMap { (testClass, cases) ->
            val ofClass = endings[testClass].orEmpty()
            cases.filter { case -> ofClass.count { case.endsWith(it) } != 1 }.map { "$testClass: generated `$it`" }
        }

        assertWithMessage("The cases $CATALOGUE lists more than once").that(twice).isEmpty()
        assertWithMessage("The tests with no row in $CATALOGUE").that(notListed).isEmpty()
        assertWithMessage("The generated cases that do not end as exactly one `generated:` row of their class says")
            .that(generatedNotListed).isEmpty()
    }

    /**
     * One row of the catalogue's table.
     *
     * @property case the function's name, or for a generated family the pattern as the row writes it.
     * @property generatedEnding for a generated family, how each of its cases' names ends. Null for one case.
     * @property line the row's line in the file, counted from 1.
     */
    private class Row(val testClass: String, val case: String, val generatedEnding: String?, val line: Int)

    private fun rows(): List<Row> {
        val lines = Files.readAllLines(CATALOGUE)
        val header = lines.indexOfFirst { it.startsWith("| Rule |") }
        assertWithMessage("$CATALOGUE has a table that starts `| Rule |`").that(header).isAtLeast(0)
        val tableRows = lines.withIndex().drop(header + 2).filter { it.value.startsWith("|") }
        return tableRows.map { (index, text) -> row(text, index + 1) }
    }

    private fun row(text: String, line: Int): Row {
        val cells = text.trim().removePrefix("|").removeSuffix("|").split(CELL_BREAK).map { it.trim() }
        assertWithMessage("$CATALOGUE line $line has four cells: the rule, where it comes from, the class and the case")
            .that(cells).hasSize(CELLS)
        val case = cells.last()
        val name = CASE_NAME.matchEntire(case.removePrefix(GENERATED).trim())?.groupValues?.get(1)
        assertWithMessage("$CATALOGUE line $line: the case is one name in backticks, after `$GENERATED` for a generated family")
            .that(name).isNotNull()
        val ending = if (case.startsWith(GENERATED)) name.orEmpty().substringAfterLast('>') else null
        return Row(cells[CELLS - 2], name.orEmpty(), ending, line)
    }

    /** The names of the `@Test` functions of every test class, by the class's simple name. */
    private fun testsByClass(): Map<String, List<String>> =
        testClasses().associate { type -> type.simpleName to testMethods(type, Test::class.java).map { it.name } }

    /** The names of the cases every `@TestFactory` function makes, by its class's simple name. Nothing is executed. */
    private fun generatedByClass(): Map<String, List<String>> = testClasses().associate { type ->
        val factories = testMethods(type, TestFactory::class.java)
        val test = if (factories.isEmpty()) null else type.getDeclaredConstructor().newInstance()
        type.simpleName to factories.flatMap { namesOf(it.invoke(test)) }
    }

    private fun testMethods(type: Class<*>, annotation: Class<out Annotation>): List<Method> =
        type.methods.filter { it.isAnnotationPresent(annotation) }

    private fun namesOf(made: Any?): List<String> = when (made) {
        is DynamicTest -> listOf(made.displayName)
        is DynamicContainer -> made.children.toList().flatMap(::namesOf)
        is Iterable<*> -> made.flatMap(::namesOf)
        is Stream<*> -> made.toList().flatMap(::namesOf)
        is Array<*> -> made.flatMap(::namesOf)
        is DynamicNode, null -> emptyList()
        else -> error("a @TestFactory gave a ${made::class.simpleName}, which this test does not know how to read")
    }

    /** Every class with a test in it: those compiled under the Maestro 3 package, and the conformance subclass. */
    private fun testClasses(): List<Class<*>> {
        val compiled = Paths.get(CatalogueTest::class.java.protectionDomain.codeSource.location.toURI())
        val names = Files.walk(compiled.resolve(PACKAGE_FOLDER)).use { paths ->
            paths.map { compiled.relativize(it).invariantSeparatorsPathString }
                .filter { it.endsWith(CLASS_FILE) }
                .map { it.removeSuffix(CLASS_FILE).replace('/', '.') }
                .toList()
        }
        val loader = CatalogueTest::class.java.classLoader
        val candidates = names.map { Class.forName(it, false, loader) } + Maestro3ConformanceTest::class.java
        val found = candidates.filter { type ->
            testMethods(type, Test::class.java).isNotEmpty() || testMethods(type, TestFactory::class.java).isNotEmpty()
        }
        val nested = found.filter { it.enclosingClass != null }.map { it.name }
        assertWithMessage(
            "The test classes inside another class. A row names a class by its simple name, so a test has to be in " +
                "a class of its own, at the top of a file",
        ).that(nested).isEmpty()
        val sameName = found.groupBy { it.simpleName }.filterValues { it.size > 1 }.keys
        assertWithMessage("The test classes that share a simple name. A row names a class by it").that(sameName).isEmpty()
        return found
    }

    private companion object {
        /** The catalogue, from the module's folder, which is where Gradle runs the tests. */
        val CATALOGUE: Path = Paths.get("src/test/kotlin/maestro3/behavior/BEHAVIOURS.md")

        const val PACKAGE_FOLDER = "maestro/flowexecutor/maestro3"
        const val CLASS_FILE = ".class"
        const val GENERATED = "generated:"
        const val CELLS = 4

        /** A `|` that ends a cell: one that is not written `\|`. */
        val CELL_BREAK = Regex("""(?<!\\)\|""")
        val CASE_NAME = Regex("""`(.+)`""")
    }
}
