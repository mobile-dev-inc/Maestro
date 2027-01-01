package maestro.flowexecutor.architecture

/**
 * One Kotlin source file, as the rules read it.
 *
 * @property path the file's path relative to `src/main/kotlin`, with `/` between segments.
 * @property text the file's text.
 */
class SourceFile(val path: String, val text: String)

/**
 * The rules for the sources under `maestro3/`, as functions over text. Each takes a file and gives one line
 * per thing it refuses, so a rule can be seen refusing a snippet without a bad file in `src/main`.
 */
object SourceRules {
    /** Each component folder under `maestro3/`, and what its files may import. */
    val MAESTRO3_FOLDERS: Map<String, List<String>> = emptyMap()

    /** The files and folders (a folder ends in `/`) that may catch, and what each one converts. */
    val CATCH_ALLOWED: Map<String, String> = emptyMap()

    /** The files that may touch the filesystem. */
    val FILE_ACCESS_ALLOWED: Set<String> = emptySet()

    /** The imports a file's folder does not allow, as `<path> imports <name>`. */
    fun importViolations(file: SourceFile): List<String> = emptyList()

    /** The calls no file under `maestro3/` may make, as `<path>: <what> on line <n> (<why it is banned>)`. */
    fun bannedCalls(file: SourceFile): List<String> = emptyList()

    /** The ways a file reaches the filesystem without being one of [FILE_ACCESS_ALLOWED]. */
    fun rawFileAccess(file: SourceFile): List<String> = emptyList()

    /** Each `catch` and `runCatching` in a file that [CATCH_ALLOWED] does not name. */
    fun catchOutsideAllowedFiles(file: SourceFile): List<String> = emptyList()

    /**
     * Each `when` that has an `else` branch beside a branch naming a member of a sealed family.
     *
     * @param families each member's simple name, and the package that declares it.
     */
    fun elseOverSealedFamily(file: SourceFile, families: Map<String, String>): List<String> = emptyList()

    /** Each place outside the evaluator that reads an `Expr`. */
    fun exprReadOutsideEvaluator(file: SourceFile): List<String> = emptyList()

    /**
     * The names a file declares as a direct subtype of one of [parents], each with the file's package. The
     * tests build the families for [elseOverSealedFamily] with this.
     */
    fun sealedFamilyMembers(file: SourceFile, parents: Set<String>): Map<String, String> = emptyMap()

    /** The package a file at [path] has to declare: the root package plus its folders, hyphens removed. */
    fun packageFor(path: String): String = ""
}
