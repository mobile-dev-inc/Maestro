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
 * Each import rule names a folder under `src/main/kotlin` and what its files may import. A rule for a new
 * package is one more test that calls [assertImportsOnly]. Three more tests keep those rules honest: every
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
     * A file's package is the module's root package plus its folder. Without this, a file in another folder
     * could declare itself part of `contract`, use the contract's internals and be used there, with no import
     * for the rules above to see.
     */
    @Test
    fun `a main source file declares the package its folder says`() {
        val files = kotlinFilesIn(MAIN_SOURCES)
        assertWithMessage("The Kotlin files found in $MAIN_SOURCES").that(files).isNotEmpty()

        val misplaced = files.mapNotNull { file ->
            val expected = SourceRules.packageFor(MAIN_SOURCES.relativize(file).joinToString("/"))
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

    // The rules for maestro3. Each one reads the files under src/main/kotlin/maestro3 and asks SourceRules, whose
    // own test shows every rule refusing a snippet. The six folder rules are the design's component table: a
    // folder's name is what the component is, and the test's name is what it must not know about.

    @Test
    fun `commands know nothing outside the flow model`() {
        assertMaestro3FolderImports("commands")
    }

    @Test
    fun `loader knows nothing of the device or of executing scripts`() {
        assertMaestro3FolderImports("loader")
    }

    @Test
    fun `interpreter knows nothing of YAML, Device, Screen or the filesystem`() {
        assertMaestro3FolderImports("interpreter")
    }

    @Test
    fun `script-engine knows nothing of commands or the device`() {
        assertMaestro3FolderImports("script-engine")
    }

    @Test
    fun `device-adapter knows nothing of flows, scripts or scope`() {
        assertMaestro3FolderImports("device-adapter")
    }

    @Test
    fun `executor holds the only wiring`() {
        assertMaestro3FolderImports("executor")
    }

    /** No folder's list admits either one, so the folder rules already refuse them. This test says so by name. */
    @Test
    fun `maestro3 imports nothing from maestro2 or maestro-orchestra`() {
        val forbidden = maestro3Sources().flatMap { SourceRules.importViolations(it) }.filter { violation ->
            OTHER_EXECUTOR_PACKAGES.any { violation.contains(" imports $it") || violation.contains(" names $it") }
        }

        assertWithMessage("Imports of $OTHER_EXECUTOR_PACKAGES under $MAESTRO3_SOURCES").that(forbidden).isEmpty()
    }

    @Test
    fun `maestro3 makes no banned call`() {
        val calls = maestro3Sources().flatMap { SourceRules.bannedCalls(it) }

        assertWithMessage("Banned calls under $MAESTRO3_SOURCES").that(calls).isEmpty()
    }

    @Test
    fun `maestro3 touches files only through the loader's resolve function and the artifact writer`() {
        val accesses = maestro3Sources().flatMap { SourceRules.rawFileAccess(it) }

        assertWithMessage("File access under $MAESTRO3_SOURCES outside ${SourceRules.FILE_ACCESS_ALLOWED}").that(accesses).isEmpty()
    }

    @Test
    fun `a WorkspaceFiles, an execution and the file a script reads from are each made in their own place`() {
        val uses = maestro3Sources().flatMap { SourceRules.confinedUses(it) }

        assertWithMessage("Under $MAESTRO3_SOURCES, outside the files SourceRules.CONFINED names").that(uses).isEmpty()
    }

    @Test
    fun `maestro3 catches only where a failure gets its type`() {
        val catches = maestro3Sources().flatMap { SourceRules.catchOutsideAllowedFiles(it) }

        assertWithMessage("Catches under $MAESTRO3_SOURCES outside ${SourceRules.CATCH_ALLOWED.keys}").that(catches).isEmpty()
    }

    @Test
    fun `no when over a command, a step, a failure or an outcome has an else`() {
        val commands = sourcesIn(MAESTRO3_SOURCES.resolve("commands"))
        val members = SourceRules.sealedFamilyMembers(commands, COMMAND_FAMILIES) +
            SourceRules.sealedFamilyMembers(sourcesIn(MAIN_SOURCES.resolve("contract")), CONTRACT_FAMILIES)
        assertWithMessage("The cases of Failure and StepOutcome found in $MAIN_SOURCES/contract")
            .that(members.keys).containsAtLeast("ExpectationFailed", "InternalError", "Passed", "Failed")
        // Once the commands and the steps are declared, finding none of them would make this test pass for nothing.
        val declared = commands.map { it.path.substringAfterLast('/') }
        if ("FlowCommands.kt" in declared) assertWithMessage("The commands found in $MAESTRO3_SOURCES/commands").that(members).containsKey("TapOnCommand")
        if ("DeviceSteps.kt" in declared) assertWithMessage("The steps found in $MAESTRO3_SOURCES/commands").that(members).containsKey("TapOnStep")

        val elses = maestro3Sources().flatMap { SourceRules.elseOverSealedFamily(it, members) }

        assertWithMessage("Whens under $MAESTRO3_SOURCES with an else beside a member of a sealed family").that(elses).isEmpty()
    }

    @Test
    fun `an Expr is read only by the evaluator`() {
        val reads = maestro3Sources().flatMap { SourceRules.exprReadOutsideEvaluator(it) }

        assertWithMessage("Uses of a case of Expr under $MAESTRO3_SOURCES outside the evaluator").that(reads).isEmpty()
    }

    /** The device adapter may import a step from `commands` and little else, and the rule knows a step by its name. */
    @Test
    fun `every device step has a name that ends in Step`() {
        val steps = SourceRules.sealedFamilyMembers(sourcesIn(MAESTRO3_SOURCES.resolve("commands")), setOf("DeviceStep")).keys

        val misnamed = steps.filterNot { it.endsWith("Step") }

        assertWithMessage("Members of DeviceStep whose name does not end in Step").that(misnamed).isEmpty()
    }

    @Test
    fun `the artifact writer knows nothing of where the workspace is`() {
        val executor = sourcesIn(MAESTRO3_SOURCES.resolve("executor"))
        val writer = executor.filter { it.path == "maestro3/executor/ArtifactWriter.kt" }
        // Once the folder has files, a writer under another name would make this test pass for nothing.
        if (executor.isNotEmpty()) assertWithMessage("$MAESTRO3_SOURCES/executor/ArtifactWriter.kt").that(writer).hasSize(1)
        val forbidden = writer.flatMap { SourceRules.importViolations(it) }

        assertWithMessage("What $MAESTRO3_SOURCES/executor/ArtifactWriter.kt may not import or name").that(forbidden).isEmpty()
    }

    @Test
    fun `the shipped listeners know nothing of control flow`() {
        val listeners = sourcesIn(MAESTRO3_SOURCES.resolve("executor")).filter { it.path.endsWith("Listener.kt") }
        val forbidden = listeners.flatMap { SourceRules.importViolations(it) }

        assertWithMessage("What the listeners in $MAESTRO3_SOURCES/executor may not import or name").that(forbidden).isEmpty()
    }

    /** The test above knows a listener by its file's name, so a listener in a file named otherwise would escape it. */
    @Test
    fun `every listener is in executor, in a file named for one`() {
        val misnamed = maestro3Sources().flatMap { SourceRules.misnamedListeners(it) }

        assertWithMessage("Listeners under $MAESTRO3_SOURCES outside executor, or in a file not named *Listener.kt").that(misnamed).isEmpty()
    }

    /** An alias could be imported where the type it stands for could not. */
    @Test
    fun `maestro3 gives no device-core, Graal or YAML type another name`() {
        val aliases = maestro3Sources().flatMap { SourceRules.aliasedLibraryTypes(it) }

        assertWithMessage("Type aliases under $MAESTRO3_SOURCES for a device-core, Graal or YAML type").that(aliases).isEmpty()
    }

    /**
     * Every rule reads one of these folders by name. A folder with another name, such as `con-tract` or
     * `maestro-3`, would be read by none of them, and so would a file beside the folders.
     */
    @Test
    fun `the main sources hold only the contract and the two executors`() {
        val unexpected = SourceRules.unexpectedTopLevelEntries(entriesOf(MAIN_SOURCES).map { it.fileName.toString() })

        assertWithMessage("Folders and files directly under $MAIN_SOURCES that are not contract, maestro2 or maestro3").that(unexpected).isEmpty()
    }

    /** A folder with no rule would be checked by none of the folder tests above. So would a Kotlin file beside the folders. */
    @Test
    fun `every folder under maestro3 has a rule`() {
        val unruled = entriesOf(MAESTRO3_SOURCES)
            .filter { if (Files.isDirectory(it)) it.fileName.toString() !in SourceRules.MAESTRO3_FOLDERS else it.extension == "kt" }
            .map { MAIN_SOURCES.relativize(it).toString() }

        assertWithMessage("Folders and Kotlin files directly under $MAESTRO3_SOURCES that no rule in SourceRules.MAESTRO3_FOLDERS covers")
            .that(unruled).isEmpty()
    }

    @Test
    fun `all six component folders exist, each with a Kotlin file`() {
        val missing = SourceRules.MAESTRO3_FOLDERS.keys.filter { kotlinFilesIn(MAESTRO3_SOURCES.resolve(it)).isEmpty() }

        assertWithMessage("Component folders under $MAESTRO3_SOURCES with no Kotlin file").that(missing).isEmpty()
    }

    /** Checks the imports of every Kotlin file in one folder of `maestro3`. A folder with no files passes. */
    private fun assertMaestro3FolderImports(folder: String) {
        val forbidden = sourcesIn(MAESTRO3_SOURCES.resolve(folder)).flatMap { SourceRules.importViolations(it) }

        assertWithMessage("Files in $MAESTRO3_SOURCES/$folder may import only what starts with one of ${SourceRules.MAESTRO3_FOLDERS[folder]}")
            .that(forbidden).isEmpty()
    }

    private fun maestro3Sources(): List<SourceFile> = sourcesIn(MAESTRO3_SOURCES)

    /** Every Kotlin file in a folder and in the folders inside it, as [SourceRules] reads one. */
    private fun sourcesIn(folder: Path): List<SourceFile> =
        kotlinFilesIn(folder).map { SourceFile(path = MAIN_SOURCES.relativize(it).joinToString("/"), text = it.readText()) }

    /** What is directly in a folder, or nothing if it is not there. */
    private fun entriesOf(folder: Path): List<Path> {
        if (!Files.isDirectory(folder)) return emptyList()
        return Files.list(folder).use { paths -> paths.sorted().toList() }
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
        const val ROOT_PACKAGE = "maestro.flowexecutor"

        /** The one package of `maestro-utils` the contract may import. It holds the artifact manifest types. */
        const val ARTIFACT_PACKAGE = "maestro.utils.artifacts."

        /** Gradle runs a module's tests from the module's directory. */
        val MAIN_SOURCES: Path = Paths.get("src/main/kotlin")

        val IMPORT = Regex("""import\s+([^\s;]+).*""")

        val PACKAGE = Regex("""package\s+([^\s;]+).*""")

        val BLOCK_COMMENT = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)

        val LINE_COMMENT = Regex("""//.*""")

        val MAESTRO3_SOURCES: Path = MAIN_SOURCES.resolve("maestro3")

        /** The packages of the Maestro 2 executor and of `maestro-orchestra`. */
        val OTHER_EXECUTOR_PACKAGES = listOf("$ROOT_PACKAGE.maestro2.", "maestro.orchestra.")

        /** The sealed interfaces in `maestro3/commands` whose members a `when` has to list. */
        val COMMAND_FAMILIES = setOf("FlowCommand", "ControlCommand", "DeviceCommand", "DeviceStep")

        /** The same, in `contract`. */
        val CONTRACT_FAMILIES = setOf("Failure", "StepOutcome")
    }
}
