package maestro.flowexecutor.architecture

import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.readText

/**
 * The module's import rules. The packages in this module compile together, so the compiler does not keep
 * them apart. These tests do.
 *
 * Each import rule names a folder under `src/main/kotlin` and what its files may import, or what they may
 * not. A rule for a new package is one more test that calls [assertImportsOnly] or [assertImportsNothingFrom]. Three more tests keep those rules honest: every
 * file's package matches its folder, every Kotlin file is under `src/main/kotlin`, and there are no Java
 * files.
 *
 * `maestro-utils` is the module both executors may import. The contract takes one package of it, the
 * artifact manifest's, because `Orchestra` uses the manifest types and can't depend on the module that
 * wraps it.
 *
 * The tests read the `import` lines of the source files, with comments taken out first. A name written out
 * in full in the code, without an import, is not seen.
 */
class ImportRulesTest {

    @Test
    fun `contract imports only the standard library, itself and the artifact package`() {
        assertImportsOnly(folder = "contract", allowed = listOf("kotlin.", "java.", "$ROOT_PACKAGE.contract.", ARTIFACT_PACKAGE))
    }

    /**
     * The two executors share the contract and nothing else. What the Maestro 2 executor may import is most
     * of the code base, so its rule is a list of what it may not: the second executor's package, and the
     * device library that executor is built on.
     */
    @Test
    fun `maestro2 imports nothing from the second executor or its device library`() {
        assertImportsNothingFrom(folder = "maestro2", forbidden = listOf("$ROOT_PACKAGE.maestro3.", "dev.mobile.devicecore."))
    }

    /**
     * A file's package is the module's root package plus its folder. Without this, a file in another folder
     * could declare itself part of `contract`, use the contract's internals and be used there, with no import
     * for the rules above to see.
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

    /**
     * Checks that no import of any Kotlin file in a folder of the main sources, or in the folders inside it,
     * starts with one of the given prefixes.
     *
     * @param folder the folder, relative to `src/main/kotlin`.
     * @param forbidden the prefixes no import may start with.
     */
    private fun assertImportsNothingFrom(folder: String, forbidden: List<String>) {
        val files = kotlinFilesIn(MAIN_SOURCES.resolve(folder))
        assertWithMessage("The Kotlin files found in $MAIN_SOURCES/$folder").that(files).isNotEmpty()

        val found = files.flatMap { file ->
            importsOf(file)
                .filter { import -> forbidden.any { import.startsWith(it) } }
                .map { "${MAIN_SOURCES.relativize(file)} imports $it" }
        }

        assertWithMessage("Files in $MAIN_SOURCES/$folder may import nothing that starts with one of $forbidden")
            .that(found).isEmpty()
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
        const val ROOT_PACKAGE = "maestro.flowexecutor"

        /** The one package of `maestro-utils` the contract may import. It holds the artifact manifest types. */
        const val ARTIFACT_PACKAGE = "maestro.utils.artifacts."

        /** Gradle runs a module's tests from the module's directory. */
        val MAIN_SOURCES: Path = Paths.get("src/main/kotlin")

        val IMPORT = Regex("""import\s+([^\s;]+).*""")

        val PACKAGE = Regex("""package\s+([^\s;]+).*""")

        val BLOCK_COMMENT = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)

        val LINE_COMMENT = Regex("""//.*""")
    }
}
