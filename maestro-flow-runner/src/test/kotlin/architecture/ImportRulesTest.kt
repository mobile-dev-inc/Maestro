package maestro.flowrunner.architecture

import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.readText

/**
 * The module's import rule: the runner knows nothing about a flow format, a command or a device. It may
 * import the contract that executors implement and nothing else of theirs, so it works the same with any
 * executor and outlives each of them.
 *
 * The module's Gradle dependencies keep most of that: it depends on the executor module only. But the
 * contract shares that module with the executors, and the compiler also lets the runner use whatever the
 * executor module exposes. So the rule is a list of what an import may start with, and anything else fails.
 * Three more tests keep the rule honest: every file's package matches its folder, every Kotlin file is
 * under `src/main/kotlin`, and there are no Java files.
 *
 * The tests read the `import` lines of the source files, with comments taken out first. A name written out
 * in full in the code, without an import, is not seen.
 */
class ImportRulesTest {

    @Test
    fun `the runner imports only the standard library, coroutines, itself, the contract, and the libraries it reads YAML and logs with`() {
        assertImportsOnly(folder = "", allowed = ALLOWED)
    }

    /**
     * A file's package is the module's root package plus its folder. Without this, a file anywhere in the
     * tree could declare itself part of another module's package and use that package's internals, with no
     * import for the rule above to see.
     */
    @Test
    fun `a main source file declares the package its folder says`() {
        val files = kotlinFilesIn(MAIN_SOURCES)
        assertWithMessage("The Kotlin files found in $MAIN_SOURCES").that(files).isNotEmpty()

        val misplaced = files.mapNotNull { file ->
            val folder = MAIN_SOURCES.relativize(file).parent?.joinToString(".")
            val expected = listOfNotNull(ROOT_PACKAGE, folder).joinToString(".")
            val declared = packageOf(file)
            if (declared == expected) null else "${MAIN_SOURCES.relativize(file)} declares package $declared, not $expected"
        }

        assertWithMessage("Files whose package is not $ROOT_PACKAGE plus their folder").that(misplaced).isEmpty()
    }

    /**
     * The rules read `src/main/kotlin`. Gradle also compiles a Kotlin file it finds in another source folder,
     * such as `src/main/java`, and such a file would escape all of them.
     */
    @Test
    fun `every main Kotlin file is under the folder the rules read`() {
        val main = MAIN_SOURCES.parent
        val elsewhere = kotlinFilesIn(main).filterNot { it.startsWith(MAIN_SOURCES) }.map { main.relativize(it).toString() }

        assertWithMessage("Kotlin files under $main that are not under $MAIN_SOURCES").that(elsewhere).isEmpty()
    }

    /** The rules read Kotlin files only, so a Java file would escape all of them. */
    @Test
    fun `the main sources hold no Java file`() {
        val main = MAIN_SOURCES.parent
        val javaFiles = filesIn(main, extension = "java").map { main.relativize(it).toString() }

        assertWithMessage("Java files under $main").that(javaFiles).isEmpty()
    }

    /**
     * Checks every import of every Kotlin file in a folder of the main sources, and in the folders inside it.
     *
     * @param folder the folder, relative to `src/main/kotlin`.
     * @param allowed the prefixes an import may start with.
     */
    private fun assertImportsOnly(folder: String, allowed: List<String>) {
        val files = kotlinFilesIn(MAIN_SOURCES.resolve(folder))
        assertWithMessage("The Kotlin files found in $MAIN_SOURCES/$folder").that(files).isNotEmpty()

        val forbidden = files.flatMap { file ->
            importsOf(file)
                .filterNot { import -> allowed.any { import.startsWith(it) } }
                .map { "${MAIN_SOURCES.relativize(file)} imports $it" }
        }

        assertWithMessage("Files in $MAIN_SOURCES/$folder may import only what starts with one of $allowed")
            .that(forbidden).isEmpty()
    }

    private fun kotlinFilesIn(folder: Path): List<Path> = filesIn(folder, extension = "kt")

    private fun filesIn(folder: Path, extension: String): List<Path> {
        if (!Files.isDirectory(folder)) return emptyList()
        return Files.walk(folder).use { paths -> paths.filter { it.extension == extension }.sorted().toList() }
    }

    /** The names a file imports, without the `import` keyword or an alias. A line may hold several, with `;` between them. */
    private fun importsOf(file: Path): List<String> =
        statementsOf(file).mapNotNull { statement -> IMPORT.matchEntire(statement)?.groupValues?.get(1) }

    /** The package a file declares, or null if it declares none. */
    private fun packageOf(file: Path): String? =
        statementsOf(file).firstNotNullOfOrNull { statement -> PACKAGE.matchEntire(statement)?.groupValues?.get(1) }

    /**
     * A file's text without its comments, split at line ends and at `;`. A comment becomes a space, so
     * `import/**/a.b` reads as `import a.b`, and an import that follows a comment on its line is still seen.
     */
    private fun statementsOf(file: Path): List<String> =
        file.readText().replace(BLOCK_COMMENT, " ").replace(LINE_COMMENT, "").lines().flatMap {
            it.split(';')
        }.map { it.trim() }

    private companion object {
        const val ROOT_PACKAGE = "maestro.flowrunner"

        /**
         * What an import may start with. `maestro.flowexecutor.contract.` is the only part of the executor
         * module on the list, and nothing of the modules that hold commands or devices is on it.
         */
        val ALLOWED = listOf(
            "kotlin.",
            "java.",
            "kotlinx.coroutines.",
            "$ROOT_PACKAGE.",
            "maestro.flowexecutor.contract.",
            // FlowSuiteConfig.fromFile reads YAML with Jackson.
            "com.fasterxml.jackson.",
            "org.slf4j.",
        )

        /** Gradle runs a module's tests from the module's directory. */
        val MAIN_SOURCES: Path = Paths.get("src/main/kotlin")

        val IMPORT = Regex("""import\s+([^\s;]+).*""")

        val PACKAGE = Regex("""package\s+([^\s;]+).*""")

        val BLOCK_COMMENT = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)

        val LINE_COMMENT = Regex("""//.*""")
    }
}
