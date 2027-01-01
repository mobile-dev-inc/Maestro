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
 * per thing it refuses, so a rule can be seen refusing a snippet without a bad file in `src/main`. A file
 * outside `maestro3/` is not checked.
 *
 * The rules read text, not types. They see a name only as it is written, so an import with an alias
 * (`import a.B as C`) hides `B` from the `else` rule and the `Expr` rule, and a name written out in full
 * without an import is not seen by the import rule.
 */
object SourceRules {
    private const val ROOT_PACKAGE = "maestro.flowexecutor"
    private const val MAESTRO3 = "$ROOT_PACKAGE.maestro3"
    private const val DEVICE_CORE = "dev.mobile.devicecore"
    private const val MAESTRO3_FOLDER = "maestro3/"

    /** What every folder may import, beside itself. */
    private val EVERY_FOLDER = listOf("kotlin.", "java.", "kotlinx.coroutines.", "$ROOT_PACKAGE.contract.")

    /** The device-core types a `DeviceStep` holds. They are values: none of them reaches a device. */
    private val DEVICE_CORE_VALUES = listOf(
        "Selector", "SelectorWithState", "State", "PresentState", "Visible", "Still", "Absent", "ScreenPoint", "Ratio",
        "AppId", "Match", "TextSource", "Relation", "withState", "visible", "still", "absent",
    ).map { "$DEVICE_CORE.prototype.api.$it" }

    /** What the script engine needs from `commands`: the interface it implements and the values that cross it. */
    private val SCRIPT_TYPES = listOf("Scripts", "ScriptOutcome", "ScriptValue", "Scope").map { "$MAESTRO3.commands.$it" }

    /** What the device adapter needs from `interpreter`: the interface it implements and the values that cross it. */
    private val DEVICE_PORT_TYPES = listOf(
        "StepDevice", "Performed", "ScreenCapture", "DevicePlatform", "StepEvidence", "ElementEvidence", "Bounds", "Point",
    ).map { "$MAESTRO3.interpreter.$it" }

    private val ARTIFACT_TYPES = listOf("ArtifactKind", "ArtifactFormat", "ArtifactManifest").map {
        "maestro.utils.artifacts.$it"
    }

    /**
     * Each component folder under `maestro3/`, and what its files may import. An entry that ends in `.` admits
     * every name under it. Any other entry admits that one name and the names nested in it.
     */
    val MAESTRO3_FOLDERS: Map<String, List<String>> = mapOf(
        "commands" to EVERY_FOLDER + "$MAESTRO3.commands." + DEVICE_CORE_VALUES,
        "loader" to EVERY_FOLDER + listOf("$MAESTRO3.loader.", "$MAESTRO3.commands.", "org.snakeyaml.engine."),
        "interpreter" to EVERY_FOLDER + listOf("$MAESTRO3.interpreter.", "$MAESTRO3.commands.") + DEVICE_CORE_VALUES + ARTIFACT_TYPES,
        "script-engine" to EVERY_FOLDER + listOf("$MAESTRO3.scriptengine.", "org.graalvm.", "okhttp3.", "okio.") + SCRIPT_TYPES,
        "device-adapter" to EVERY_FOLDER +
            listOf("$MAESTRO3.deviceadapter.", "$DEVICE_CORE.", "$MAESTRO3.commands.", "com.fasterxml.jackson.") + DEVICE_PORT_TYPES,
        "executor" to EVERY_FOLDER + listOf("$MAESTRO3.", "maestro.utils.", "com.fasterxml.jackson."),
    )

    /** The files and folders (a folder ends in `/`) that may catch, and what each one converts. */
    val CATCH_ALLOWED: Map<String, String> = mapOf(
        "maestro3/device-adapter/" to "an environment error becomes DeviceUnavailable",
        "maestro3/script-engine/" to "a JS error becomes ScriptFailed",
        "maestro3/interpreter/ExecuteStep.kt" to "anything else inside a step becomes InternalError, and the caller's cancel becomes Cancelled",
        "maestro3/interpreter/Events.kt" to "a listener that throws becomes a log line",
        "maestro3/loader/YamlTree.kt" to "a parse error becomes a diagnostic",
        "maestro3/loader/WorkspaceFiles.kt" to "a read error becomes a diagnostic",
        "maestro3/executor/ArtifactWriter.kt" to "InvalidArtifactPathException becomes a rejection",
        "maestro3/executor/FlowExecution.kt" to "a throw where no step is open becomes InternalError, with the manifest and FlowFinished still sent",
    )

    /** The files that may touch the filesystem. */
    val FILE_ACCESS_ALLOWED: Set<String> =
        setOf("maestro3/loader/WorkspaceFiles.kt", "maestro3/executor/ArtifactWriter.kt")

    private const val FILES_WHY = "only loader/WorkspaceFiles.kt and executor/ArtifactWriter.kt touch files"
    private const val CATCH_WHY = "a catch belongs where a failure gets its type"
    private const val ELSE_WHY = "a new member has to fail to compile until this when handles it"
    private const val EXPR_WHY = "an Expr is read only by the evaluator"
    private const val LOADER_EXPR_WHY = "the loader may construct an Expr and never read one"
    private const val PROPERTIES_WHY = "system properties are the caller's to pass in"

    /** Read in code, with comments and the text of strings taken out. */
    private val BANNED_CALLS = listOf(
        Finding(Regex("""\bSystem\s*\.\s*getenv\b"""), "System.getenv", "the process environment is the caller's to pass in"),
        Finding(Regex("""\bSystem\s*\.\s*getProperty\b"""), "System.getProperty", PROPERTIES_WHY),
        Finding(Regex("""\bSystem\s*\.\s*getProperties\b"""), "System.getProperties", PROPERTIES_WHY),
        Finding(Regex("""\brunBlocking\b"""), "runBlocking", "only an entry point may block a thread"),
        Finding(Regex("""\bThread\s*\.\s*sleep\b"""), "Thread.sleep", "a wait suspends and never blocks a thread"),
    )

    /** Read with strings left in: the name of the system property that holds the working directory. */
    private val WORKING_DIRECTORY =
        Finding(Regex(""""user\.dir""""), "\"user.dir\"", "the working directory is not the workspace")

    /** `java.nio.file.Path`, the type, is not here: naming a path is not touching a file. Group 1 is what gets reported. */
    private val FILE_ACCESS = listOf(
        Regex("""\b(java\.io\.(?:File|FileInputStream|FileOutputStream|FileReader|FileWriter))\b"""),
        Regex("""\b(java\.nio\.file\.(?:Files|Paths|FileSystems))\b"""),
        Regex("""\b(java\.io\.\*|java\.nio\.file\.\*)"""),
        Regex("""\b(kotlin\.io\.path\.[\w.*]+)"""),
        Regex("""\b(Path\.of)\s*\("""),
        // toAbsolutePath reads the working directory.
        Regex("""\.\s*(toFile|toAbsolutePath|readText|writeText|readBytes|writeBytes)\s*\("""),
    )

    private val CATCHES = listOf(Regex("""\b(catch)\s*\("""), Regex("""\b(runCatching)\b"""))

    private val IMPORT = Regex("""import\s+([^\s;]+).*""")
    private val PACKAGE = Regex("""package\s+([^\s;]+).*""")
    private val IMPORT_IN_CODE = Regex("""\bimport\s+[\w.*]+""")
    private val WHEN = Regex("""\bwhen\b""")
    private val BRANCH_END = Regex("""[\n;}]""")
    private val BRANCH_NAME = Regex("""(?:!?is\s+)?([A-Za-z_][\w.]*)(?:<.*>)?""")
    private val DECLARATION = Regex("""\b(?:class|object|interface)\s+([A-Za-z_]\w*)""")
    private val SUPERTYPE_NAME = Regex("""[\w.]+""")
    private val EXPR_CASE = Regex("""\b(Literal|Script|TextTemplate)\b""")
    private val EXPR_FIELD = Regex("""\s*\??\.\s*(?:value|source|parts)\b""")
    private val TYPE_TEST_BEFORE = Regex("""\bis\s+$""")
    private val EVALUATOR_FILES =
        setOf("maestro3/commands/Expr.kt", "maestro3/commands/Evaluate.kt", "maestro3/commands/Describe.kt")

    /** The imports a file's folder does not allow, as `<path> imports <name>`. */
    fun importViolations(file: SourceFile): List<String> {
        if (!file.path.startsWith(MAESTRO3_FOLDER)) return emptyList()
        val allowed = MAESTRO3_FOLDERS[file.path.removePrefix(MAESTRO3_FOLDER).substringBefore('/', missingDelimiterValue = "")]
            ?: return listOf("${file.path} is in a folder that has no import rule")

        val refused = importsOf(file.text).filterNot { import -> allowed.any { admits(it, import) } }
        return refused.map { "${file.path} imports $it" }
    }

    /** The calls no file under `maestro3/` may make, as `<path>: <what> on line <n> (<why it is banned>)`. */
    fun bannedCalls(file: SourceFile): List<String> {
        if (!file.path.startsWith(MAESTRO3_FOLDER)) return emptyList()
        val code = SourceText.withoutCommentsAndStrings(file.text)
        val withStrings = SourceText.withoutComments(file.text)

        val hits = BANNED_CALLS.flatMap { finding -> finding.pattern.findAll(code).map { it.range.first to finding } } +
            WORKING_DIRECTORY.pattern.findAll(withStrings).map { it.range.first to WORKING_DIRECTORY }
        return hits.sortedBy { it.first }.map { (offset, finding) -> line(file, finding.what, code, offset, finding.why) }
    }

    /** The ways a file reaches the filesystem without being one of [FILE_ACCESS_ALLOWED]. */
    fun rawFileAccess(file: SourceFile): List<String> {
        if (!file.path.startsWith(MAESTRO3_FOLDER) || file.path in FILE_ACCESS_ALLOWED) return emptyList()
        return firstGroups(file, FILE_ACCESS, FILES_WHY)
    }

    /** Each `catch` and `runCatching` in a file that [CATCH_ALLOWED] does not name. A `try` with only a `finally` is fine. */
    fun catchOutsideAllowedFiles(file: SourceFile): List<String> {
        val allowed = CATCH_ALLOWED.keys.any { if (it.endsWith("/")) file.path.startsWith(it) else file.path == it }
        if (!file.path.startsWith(MAESTRO3_FOLDER) || allowed) return emptyList()
        return firstGroups(file, CATCHES, CATCH_WHY)
    }

    /**
     * Each `when` that has an `else` branch beside a branch naming a member of a sealed family: `is X ->`,
     * `X ->`, `is A, is B ->` or a qualified `is Outer.X ->`. A `when` inside another is read on its own, and a
     * `when` with no subject is not read, because its branches are conditions.
     *
     * A name is a member only when the file's imports or its own package lead to the family's package, so a
     * class of the same name from somewhere else is not taken for one.
     *
     * @param families each member's simple name, and the package that declares it.
     */
    fun elseOverSealedFamily(file: SourceFile, families: Map<String, String>): List<String> {
        if (!file.path.startsWith(MAESTRO3_FOLDER)) return emptyList()
        val code = SourceText.withoutCommentsAndStrings(file.text)
        val imports = importsOf(file.text)
        val ownPackage = packageOf(file)

        return WHEN.findAll(code).flatMap { keyword ->
            val names = whenBody(code, keyword.range.last + 1)?.let { branchNames(it) }.orEmpty()
            val members = names.filter { isMember(it, families, imports, ownPackage) }
            val elseBeside = if ("else" in names) members else emptyList()
            elseBeside.map { line(file, "else beside $it in the when", code, keyword.range.first, ELSE_WHY) }
        }.toList()
    }

    /**
     * Each place outside the evaluator's three files that names a case of `Expr`. The loader may call a case's
     * constructor and do nothing else with it. Every other folder may not name one at all.
     */
    fun exprReadOutsideEvaluator(file: SourceFile): List<String> {
        if (!file.path.startsWith(MAESTRO3_FOLDER) || file.path in EVALUATOR_FILES) return emptyList()
        val code = SourceText.withoutCommentsAndStrings(file.text)
        if (!file.path.startsWith("maestro3/loader/")) {
            return EXPR_CASE.findAll(code).map { line(file, it.value, code, it.range.first, EXPR_WHY) }.toList()
        }

        val imports = IMPORT_IN_CODE.findAll(code).map { it.range }.toList()
        return EXPR_CASE.findAll(code)
            .filterNot { name -> imports.any { name.range.first in it } || isConstructionOnly(code, name.range) }
            .map { line(file, it.value, code, it.range.first, LOADER_EXPR_WHY) }
            .toList()
    }

    /**
     * The names a file declares as a direct subtype of one of [parents], each with the file's package. The
     * tests build the families for [elseOverSealedFamily] with this.
     */
    fun sealedFamilyMembers(file: SourceFile, parents: Set<String>): Map<String, String> {
        val code = SourceText.withoutCommentsAndStrings(file.text)
        val ownPackage = packageOf(file)

        return DECLARATION.findAll(code)
            .filter { declaration -> supertypesAt(code, declaration.range.last + 1).any { it in parents } }
            .associate { it.groupValues[1] to ownPackage }
    }

    /** Not built yet: the members across several files, found one file at a time. */
    fun sealedFamilyMembers(files: List<SourceFile>, parents: Set<String>): Map<String, String> =
        files.fold(emptyMap()) { found, file -> found + sealedFamilyMembers(file, parents) }

    /** Not built yet. */
    fun aliasedLibraryTypes(file: SourceFile): List<String> = emptyList<String>().also { file.path }

    /** Not built yet. */
    fun unexpectedTopLevelEntries(names: List<String>): List<String> = names.take(0)

    /** The package a file at [path] has to declare: the root package plus its folders, hyphens removed. */
    fun packageFor(path: String): String =
        (listOf(ROOT_PACKAGE) + path.split('/').dropLast(1).map { it.replace("-", "") }).joinToString(".")

    private class Finding(val pattern: Regex, val what: String, val why: String)

    private fun admits(entry: String, import: String): Boolean =
        if (entry.endsWith(".")) import.startsWith(entry) else import == entry || import.startsWith("$entry.")

    private fun line(file: SourceFile, what: String, code: String, offset: Int, why: String): String =
        "${file.path}: $what on line ${code.take(offset).count { it == '\n' } + 1} ($why)"

    /** One line for each match of each pattern, in the order they are written, reporting the pattern's first group. */
    private fun firstGroups(file: SourceFile, patterns: List<Regex>, why: String): List<String> {
        val code = SourceText.withoutCommentsAndStrings(file.text)
        return patterns.flatMap { pattern -> pattern.findAll(code).mapNotNull { it.groups[1] } }
            .sortedBy { it.range.first }
            .map { line(file, it.value, code, it.range.first, why) }
    }

    /** The names a file imports, without the `import` keyword or an alias. A line may hold several, with `;` between them. */
    private fun importsOf(text: String): List<String> =
        statementsOf(text).mapNotNull { statement -> IMPORT.matchEntire(statement)?.groupValues?.get(1) }

    /** The package a file declares, or the one its folder says when it declares none. */
    private fun packageOf(file: SourceFile): String =
        statementsOf(file.text).firstNotNullOfOrNull { statement -> PACKAGE.matchEntire(statement)?.groupValues?.get(1) }
            ?: packageFor(file.path)

    private fun statementsOf(text: String): List<String> =
        SourceText.withoutComments(text).lines().flatMap { it.split(';') }.map { it.trim() }

    /** The text between the braces of the `when` whose keyword ends at [from], or null when it has no subject. */
    private fun whenBody(code: String, from: Int): String? {
        val subject = SourceText.skipSpace(code, from)
        if (code.getOrNull(subject) != '(') return null
        val open = SourceText.skipSpace(code, SourceText.closingOf(code, subject) + 1)
        if (code.getOrNull(open) != '{') return null
        return code.substring(open + 1, SourceText.closingOf(code, open))
    }

    /**
     * What the branches of a `when` name, `else` included. A branch that is not a plain name, such as a string or
     * `in 1..3`, gives nothing.
     */
    private fun branchNames(body: String): List<String> {
        val flat = SourceText.withoutNested(body)
        val arrows = Regex("->").findAll(flat).map { it.range }.toList()

        return arrows.flatMapIndexed { index, arrow ->
            val sinceLastBranch = flat.substring(if (index == 0) 0 else arrows[index - 1].last + 1, arrow.first)
            conditionOf(sinceLastBranch).split(',').mapNotNull { BRANCH_NAME.matchEntire(it.trim())?.groupValues?.get(1) }
        }
    }

    /**
     * The condition at the end of [text], which starts with the result of the branch before it. The condition
     * is the last line, and the lines before it for as long as they end in a comma.
     */
    private fun conditionOf(text: String): String {
        val lines = text.split(BRANCH_END).map { it.trim() }.filter { it.isNotEmpty() }
        val first = lines.indices.reversed().firstOrNull { it == 0 || !lines[it - 1].endsWith(",") } ?: return ""
        return lines.drop(first).joinToString(" ")
    }

    private fun isMember(name: String, families: Map<String, String>, imports: List<String>, ownPackage: String): Boolean {
        val familyPackage = families[name.substringAfterLast('.')] ?: return false
        val first = name.substringBefore('.')
        return ownPackage == familyPackage ||
            name.startsWith("$familyPackage.") ||
            imports.any { it.startsWith("$familyPackage.") && (it.endsWith(".$first") || it.endsWith(".*")) }
    }

    /** The simple names of the supertypes of the declaration whose name ends at [from]. */
    private fun supertypesAt(code: String, from: Int): List<String> {
        var at = SourceText.skipSpace(code, from)
        if (code.getOrNull(at) == '<') at = SourceText.skipSpace(code, SourceText.closingOf(code, at) + 1)
        if (code.getOrNull(at) == '(') at = SourceText.skipSpace(code, SourceText.closingOf(code, at) + 1)
        if (code.getOrNull(at) != ':') return emptyList()

        val flat = SourceText.withoutNested(code.substring(at + 1).substringBefore('{'))
        val lines = flat.lines()
        val last = lines.indices.firstOrNull { !lines[it].trim().endsWith(",") && lines[it].isNotBlank() } ?: lines.lastIndex
        return lines.take(last + 1).joinToString(" ").split(',')
            .mapNotNull { SUPERTYPE_NAME.find(it)?.value?.substringAfterLast('.') }
    }

    /** Whether the name at [name] is a constructor call that is not matched on and whose result is not read. */
    private fun isConstructionOnly(code: String, name: IntRange): Boolean {
        var open = SourceText.skipSpace(code, name.last + 1)
        if (code.getOrNull(open) == '<') open = SourceText.skipSpace(code, SourceText.closingOf(code, open) + 1)
        if (code.getOrNull(open) != '(') return false

        val after = code.substring(SourceText.closingOf(code, open) + 1)
        return !TYPE_TEST_BEFORE.containsMatchIn(code.substring(0, name.first)) && !EXPR_FIELD.matchesAt(after, 0)
    }
}

/**
 * Kotlin source as text: taking out comments and strings, and matching brackets. Every function that takes
 * something out puts spaces in its place, so an offset and a line number mean the same before and after.
 */
private object SourceText {
    private const val RAW_QUOTE = "\"\"\""
    private val OPENING = mapOf('(' to ')', '{' to '}', '[' to ']', '<' to '>')

    /** [text] with each comment blanked. Strings stay. */
    fun withoutComments(text: String): String = Blanker(text, blankStrings = false).run()

    /**
     * [text] with each comment and the text of each string and character blanked. The quotes stay, and so does
     * the code inside a string's `${...}`.
     */
    fun withoutCommentsAndStrings(text: String): String = Blanker(text, blankStrings = true).run()

    fun skipSpace(text: String, from: Int): Int {
        var at = from
        while (at < text.length && text[at].isWhitespace()) at++
        return at
    }

    /** The offset of the bracket that closes the one at [open], or the end of the text when nothing closes it. */
    fun closingOf(text: String, open: Int): Int {
        val opening = text[open]
        val closing = OPENING.getValue(opening)
        var depth = 0
        for (at in open until text.length) {
            if (text[at] == opening) depth++
            // The > of an arrow closes nothing.
            if (text[at] == closing && !(closing == '>' && text[at - 1] == '-')) depth--
            if (depth == 0) return at
        }
        return text.length
    }

    /** [text] with everything inside round, curly and square brackets blanked, line ends included. The brackets stay. */
    fun withoutNested(text: String): String {
        val out = StringBuilder(text)
        var depth = 0
        text.forEachIndexed { at, char ->
            if (char in ")}]") depth--
            if (depth > 0) out[at] = ' '
            if (char in "({[") depth++
        }
        return out.toString()
    }

    /** One pass over a file that blanks what is not code. */
    private class Blanker(private val text: String, private val blankStrings: Boolean) {
        private val out = StringBuilder(text)
        private var at = 0

        fun run(): String {
            code(untilClosingBrace = false)
            return out.toString()
        }

        /** Reads code up to the end of the text, or up to the `}` that closes a string's `${`. */
        private fun code(untilClosingBrace: Boolean) {
            var depth = 0
            while (at < text.length) {
                val char = text[at]
                when {
                    text.startsWith("//", at) -> lineComment()
                    text.startsWith("/*", at) -> blockComment()
                    text.startsWith(RAW_QUOTE, at) -> string(quote = RAW_QUOTE)
                    char == '"' -> string(quote = "\"")
                    char == '\'' -> character()
                    char == '}' && untilClosingBrace && depth == 0 -> return
                    else -> {
                        if (char == '{') depth++
                        if (char == '}') depth--
                        at++
                    }
                }
            }
        }

        private fun lineComment() {
            val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
            blank(at, end)
            at = end
        }

        /** A block comment may hold another. */
        private fun blockComment() {
            val start = at
            var depth = 0
            do {
                if (text.startsWith("/*", at)) depth++
                if (text.startsWith("*/", at)) depth--
                at += if (text.startsWith("/*", at) || text.startsWith("*/", at)) 2 else 1
            } while (depth > 0 && at < text.length)
            blank(start, at)
        }

        /** A string, from its opening quote. The code inside each `${...}` is read as code. */
        private fun string(quote: String) {
            at += quote.length
            var textStart = at
            while (at < text.length && !text.startsWith(quote, at)) {
                when {
                    quote != RAW_QUOTE && text[at] == '\\' -> at += 2
                    text.startsWith("\${", at) -> {
                        if (blankStrings) blank(textStart, at)
                        at += 2
                        code(untilClosingBrace = true)
                        at++
                        textStart = at
                    }
                    else -> at++
                }
            }
            if (blankStrings) blank(textStart, at)
            at += quote.length
        }

        private fun character() {
            var end = at + 1
            if (text.getOrNull(end) == '\\') end += 2
            while (end < text.length && text[end] != '\'' && text[end] != '\n') end++
            if (blankStrings) blank(at + 1, end)
            at = end + 1
        }

        private fun blank(from: Int, until: Int) {
            for (index in from until minOf(until, text.length)) if (out[index] != '\n') out[index] = ' '
        }
    }
}
