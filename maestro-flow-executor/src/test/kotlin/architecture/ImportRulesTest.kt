package maestro.flowexecutor.architecture

import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.readLines

/**
 * The module's import rules. The packages in this module compile together, so the compiler does not keep
 * them apart. These tests do.
 *
 * Each rule names a folder under `src/main/kotlin` and what its files may import. A rule for a new package
 * is one more test that calls [assertImportsOnly].
 *
 * The tests read the `import` lines of the source files. A name written out in full in the code, without an
 * import, is not seen.
 */
class ImportRulesTest {

    @Test
    fun `contract imports only the standard library and itself`() {
        assertImportsOnly(folder = "contract", allowed = listOf("kotlin.", "java.", "$ROOT_PACKAGE.contract."))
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

    private fun kotlinFilesIn(folder: Path): List<Path> {
        if (!Files.isDirectory(folder)) return emptyList()
        return Files.walk(folder).use { paths -> paths.filter { it.extension == "kt" }.sorted().toList() }
    }

    /** The names a file imports, without the `import` keyword or an alias. */
    private fun importsOf(file: Path): List<String> =
        file.readLines().mapNotNull { line -> IMPORT.matchEntire(line.trim())?.groupValues?.get(1) }

    private companion object {
        const val ROOT_PACKAGE = "maestro.flowexecutor"

        /** Gradle runs a module's tests from the module's directory. */
        val MAIN_SOURCES: Path = Paths.get("src/main/kotlin")

        val IMPORT = Regex("""import\s+([^\s;]+).*""")
    }
}
