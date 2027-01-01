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
 * The rules read text, not types, so each one is a list of the ways of writing something, and a way that is
 * not on the list passes. Known gaps:
 * - The `else` rule reads a `when` whose branches name a member. It does not see `if (failure is X) ... else ...`,
 *   a `when` over something else that stands for the member (`when (command.name) { "runScript" -> ... }`), or
 *   a `when` whose subject has a family's type and whose branches name no member.
 * - A type can be reached without being named: `adapter.device.screen` from `executor/` if the adapter's device
 *   is not private, or a class that wraps a device-core type in place of the refused `typealias`.
 * - A public helper in one of the evaluator's three files (`fun <T> Expr<T>.literalOrNull()`) lets any folder
 *   read an `Expr`. In `loader/`, `expr == Literal(0)` reads one by equality.
 * - A name written in full is looked for in a fixed list of packages, while an import is held to a list of what
 *   is allowed. `org.slf4j.LoggerFactory.getLogger(...)` written in full passes.
 * - `loader/YamlTree.kt` may read `.value`, so a helper elsewhere in the loader whose inferred type is a case
 *   of `Expr` could be read there without a name.
 */
object SourceRules {
    private const val ROOT_PACKAGE = "maestro.flowexecutor"
    private const val MAESTRO3 = "$ROOT_PACKAGE.maestro3"
    private const val DEVICE_CORE = "dev.mobile.devicecore"
    private const val MAESTRO3_FOLDER = "maestro3/"

    /** What every folder may import, beside itself. */
    private val EVERY_FOLDER = listOf("kotlin.", "java.", "kotlinx.coroutines.")

    private const val CONTRACT = "$ROOT_PACKAGE.contract."

    /**
     * What `commands`, the script engine and the device adapter need from the contract: failures, their codes,
     * a step's outcome and a diagnostic. The rest of the contract is about flows, options, listeners and events,
     * which those three do not know.
     */
    private val CONTRACT_VALUES = listOf(
        "Failure", "ExpectationFailed", "AppCrashed", "FlowInvalid", "ScriptFailed", "DeviceUnavailable", "Cancelled",
        "InternalError", "FailureCodes", "StepOutcome", "Diagnostic",
    ).map { "$CONTRACT$it" }

    /** The device-core types a `DeviceStep` holds. They are values: none of them reaches a device. */
    private val DEVICE_CORE_VALUES = listOf(
        "Selector", "SelectorWithState", "State", "PresentState", "Visible", "Still", "Absent", "ScreenPoint", "Ratio",
        "AppId", "Match", "TextSource", "Relation", "withState", "visible", "still", "absent",
    ).map { "$DEVICE_CORE.prototype.api.$it" }

    /**
     * What the script engine needs from `commands`: the interface it implements, the values that cross it, the
     * platform a script can read and the codes of the failures it gives. It is handed a `ScriptScope` and not a
     * `Scope`, which holds the app under test.
     */
    private val SCRIPT_TYPES = listOf(
        "Scripts", "ScriptSyntax", "ScriptOutcome", "ScriptValue", "ScriptScope", "DevicePlatform", "Maestro3FailureCodes",
    ).map { "$MAESTRO3.commands.$it" }

    /**
     * What the device adapter needs from `commands`: the steps it performs, the platform it is told and the
     * codes of the failures it gives. A step is known by its name, which ends in `Step`.
     */
    private val STEP_TYPES = listOf("*Step", "DevicePlatform", "Maestro3FailureCodes").map { "$MAESTRO3.commands.$it" }

    /** The values that cross the interpreter's ports. */
    private val PORT_VALUES = listOf("Performed", "ScreenCapture", "StepEvidence", "ElementEvidence", "Bounds", "Point")

    /**
     * What the device adapter needs from `interpreter`: the interface it implements, the values that cross it,
     * and the clock, which is the one the interpreter uses.
     */
    private val DEVICE_PORT_TYPES = (PORT_VALUES + listOf("StepDevice", "Clock")).map { "$MAESTRO3.interpreter.$it" }

    /** What a shipped listener may take from `interpreter`: the ports it is given and the values that cross them. */
    private val LISTENER_PORT_TYPES =
        (PORT_VALUES + listOf("StepEvidenceListener", "ArtifactSink", "ArtifactWrite", "Clock")).map {
            "$MAESTRO3.interpreter.$it"
        }

    private val ARTIFACT_TYPES = listOf("ArtifactKind", "ArtifactFormat", "ArtifactManifest").map {
        "maestro.utils.artifacts.$it"
    }

    /** What puts a file in the bundle. */
    private val BUNDLE_TYPES = listOf("ArtifactCollector", "BundleLayout", "ArtifactManifestWriter").map {
        "maestro.utils.artifacts.$it"
    }

    private const val LISTENER_FILES = """maestro3/executor/(.*/)?[^/]*Listener\.kt"""

    /**
     * Each component folder under `maestro3/`, and what its files may import or name in full. An entry that ends
     * in `.` admits every name under it. An entry with a `*` admits the names that fit it, the `*` standing for
     * part of one name. Any other entry admits that one name. An entry that admits a name admits the names
     * nested in it.
     */
    val MAESTRO3_FOLDERS: Map<String, List<String>> = mapOf(
        "commands" to EVERY_FOLDER + CONTRACT_VALUES + "$MAESTRO3.commands." + DEVICE_CORE_VALUES,
        "loader" to EVERY_FOLDER + listOf(CONTRACT, "$MAESTRO3.loader.", "$MAESTRO3.commands.", "org.snakeyaml.engine."),
        "interpreter" to EVERY_FOLDER + listOf(CONTRACT, "$MAESTRO3.interpreter.", "$MAESTRO3.commands.") +
            DEVICE_CORE_VALUES + ARTIFACT_TYPES,
        "script-engine" to EVERY_FOLDER + CONTRACT_VALUES +
            listOf("$MAESTRO3.scriptengine.", "org.graalvm.", "okhttp3.", "okio.") + SCRIPT_TYPES,
        "device-adapter" to EVERY_FOLDER + CONTRACT_VALUES +
            listOf("$MAESTRO3.deviceadapter.", "$DEVICE_CORE.", "com.fasterxml.jackson.") + STEP_TYPES + DEVICE_PORT_TYPES,
        "executor" to EVERY_FOLDER + listOf(CONTRACT, "$MAESTRO3.", "maestro.utils.", "com.fasterxml.jackson."),
    )

    /**
     * What one file may name beyond its folder's list. The contract types an executor by its device, so the
     * class that implements `FlowExecutor` has to name device-core's `Device`. Nothing else in `executor/` may.
     */
    private val FILE_ADMITS =
        mapOf("maestro3/executor/Maestro3FlowExecutor.kt" to listOf("$DEVICE_CORE.prototype.api.Device"))

    /** What some files may not name although their folder's list admits it. The component table's narrower rows. */
    private val REFUSALS = listOf(
        Refusal(
            files = Regex("maestro3/loader/.*"),
            names = listOf("Scripts", "ScriptOutcome", "Scope", "Evaluator", "evaluate").map { "$MAESTRO3.commands.$it" },
            why = "the loader does not execute scripts",
        ),
        Refusal(
            files = Regex("maestro3/loader/.*"),
            names = listOf("FlowListener", "FlowEvent", "FlowStarted", "StepStarted", "StepFinished", "ArtifactWritten", "FlowFinished")
                .map { "$CONTRACT$it" },
            why = "the loader reads a flow and sends no events",
        ),
        Refusal(
            files = Regex("maestro3/executor/ArtifactWriter\\.kt"),
            names = listOf("$MAESTRO3.loader.", "$ROOT_PACKAGE.contract.FlowFile"),
            why = "the artifact writer does not know where the workspace is",
        ),
        Refusal(
            files = Regex(LISTENER_FILES),
            names = listOf("loader.", "interpreter.", "deviceadapter.", "scriptengine.", "commands.Flow", "commands.LoadedFlow", "commands.*Command")
                .map { "$MAESTRO3.$it" },
            except = LISTENER_PORT_TYPES,
            why = "a shipped listener does not know control flow",
        ),
        Refusal(
            files = Regex("""maestro3/executor/(?!ArtifactWriter\.kt$).*"""),
            names = BUNDLE_TYPES,
            why = "only the artifact writer puts a file in the bundle",
        ),
    )

    /** The packages a name written in full, with no import, is looked for in. */
    private val FULL_NAME = Regex(
        """(?<![\w.])(?:dev\.mobile\.devicecore|org\.graalvm|org\.snakeyaml|okhttp3|okio|com\.fasterxml\.jackson""" +
            """|maestro\.orchestra|maestro\.flowexecutor|maestro\.utils)(?:\.\w+)+""",
    )

    /** The libraries only one folder may use. A `typealias` would carry one of their types out under a name no rule knows. */
    private val LIBRARY_ROOTS = listOf("$DEVICE_CORE.", "org.graalvm.", "org.snakeyaml.")

    /** The folders directly under `src/main/kotlin`. The rules above read `maestro3/`, and the contract's own rule reads `contract/`. */
    private val TOP_LEVEL_FOLDERS = setOf("contract", "maestro2", "maestro3")

    /**
     * The files and folders (a folder ends in `/`) that may catch, and what each one converts. The device adapter
     * and the script engine are allowed as folders, because which of their files catch is theirs to decide.
     */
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

    /**
     * Something only some files may write.
     *
     * @property what how a finding names it.
     * @property files the files that may write it. An entry that ends in `/` is a folder.
     */
    class Confined(val what: String, val pattern: Regex, val files: List<String>, val why: String)

    private const val WORKSPACE_WHY = "whoever builds a WorkspaceFiles chooses the root it reads under"
    private const val EXECUTION_WHY = "an execution starts in Maestro3FlowExecutor and nowhere else"
    private const val MENTIONING_WHY = "the file a script's upload is resolved from is set in one place"
    private const val SCOPE_FILE = "maestro3/interpreter/ExecuteStep.kt"

    /** A call of the constructor of [name], and not the declaration of the class. */
    private fun building(name: String) = Regex("""(?<!class\s)\b$name\s*\(""")

    /**
     * The loader and the execution each build the one `WorkspaceFiles` they read through, and the root they
     * give it is the flow file's. `Maestro3FlowExecutor` builds the one `FlowExecution`. The file a script's
     * upload is resolved from is put in a scope by `interpreter/ExecuteStep.kt`; the loader, which makes that
     * value, puts it on what it loads.
     */
    val CONFINED: List<Confined> = listOf(
        Confined(
            "WorkspaceFiles(",
            building("WorkspaceFiles"),
            listOf("maestro3/loader/Loader.kt", "maestro3/executor/FlowExecution.kt"),
            WORKSPACE_WHY,
        ),
        Confined("FlowExecution(", building("FlowExecution"), listOf("maestro3/executor/Maestro3FlowExecutor.kt"), EXECUTION_WHY),
        Confined("ScriptScope(", building("ScriptScope"), listOf(SCOPE_FILE), MENTIONING_WHY),
        Confined("mentioningFile =", Regex("""\bmentioningFile\s*=(?!=)"""), listOf(SCOPE_FILE, "maestro3/loader/"), MENTIONING_WHY),
    )

    private const val FILES_WHY = "only loader/WorkspaceFiles.kt and executor/ArtifactWriter.kt touch files"
    private const val CATCH_WHY = "a catch belongs where a failure gets its type"
    private const val ELSE_WHY = "a new member has to fail to compile until this when handles it"
    private const val EXPR_WHY = "an Expr is read only by the evaluator"
    private const val LOADER_EXPR_WHY = "the loader may construct an Expr and never read one"
    private const val PROPERTIES_WHY = "system properties are the caller's to pass in"
    private const val SLEEP_WHY = "a wait suspends and never blocks a thread"
    private const val OWN_NAME_WHY = "System and Thread are used by their own names, so the banned calls can be seen"
    private const val ALIAS_WHY = "a device-core, Graal or YAML type keeps its own name, so the rules can see it"

    /** Read in code, with comments and the text of strings taken out. A call and a reference (`System::getenv`) both count. */
    private val BANNED_CALLS = listOf(
        Finding(Regex("""(?<![\w.])System\s*(?:\.|::)\s*getenv\b"""), "System.getenv", "the process environment is the caller's to pass in"),
        Finding(Regex("""(?<![\w.])System\s*(?:\.|::)\s*getProperty\b"""), "System.getProperty", PROPERTIES_WHY),
        Finding(Regex("""(?<![\w.])System\s*(?:\.|::)\s*getProperties\b"""), "System.getProperties", PROPERTIES_WHY),
        Finding(Regex("""\brunBlocking\b"""), "runBlocking", "only an entry point may block a thread"),
        Finding(Regex("""(?<![\w.])Thread\s*(?:\.|::)\s*sleep\b"""), "Thread.sleep", SLEEP_WHY),
        Finding(Regex("""\bTimeUnit\s*\.\s*\w+\s*(?:\.|::)\s*sleep\b"""), "TimeUnit sleep", SLEEP_WHY),
        // Written in full only to import it, and an import can rename it or bring in one of its functions.
        Finding(Regex("""\bjava\.lang\.System\b"""), "java.lang.System", OWN_NAME_WHY),
        Finding(Regex("""\bjava\.lang\.Thread\b"""), "java.lang.Thread", OWN_NAME_WHY),
    )

    /** Read with strings left in: the name of the system property that holds the working directory. */
    private val WORKING_DIRECTORY =
        Finding(Regex(""""user\.dir""""), "\"user.dir\"", "the working directory is not the workspace")

    /**
     * `java.nio.file.Path`, the type, is not here: naming a path is not touching a file. What a `Path` can do
     * with no import is here: become a `File`, a URI or a real path, and hand over its filesystem. Group 1 is
     * what gets reported.
     */
    private val FILE_ACCESS = listOf(
        Regex("""\b(java\.io\.(?:File|FileInputStream|FileOutputStream|FileReader|FileWriter|RandomAccessFile|PrintWriter|PrintStream))\b"""),
        Regex("""\b(java\.util\.(?:Scanner|logging\.FileHandler|zip\.ZipFile))\b"""),
        // The script engine may use okio for a request's body. These are okio's ways to a file.
        Regex("""\b(okio\.(?:FileSystem|Path|source|sink))\b"""),
        Regex("""\b(okio\.\*|java\.util\.\*|java\.util\.zip\.\*|java\.util\.logging\.\*)"""),
        Regex("""\b(java\.nio\.file\.(?:Files|Paths|FileSystems|FileSystem))\b"""),
        Regex("""\b(java\.nio\.channels\.(?:FileChannel|AsynchronousFileChannel))\b"""),
        Regex("""\b(java\.io\.\*|java\.nio\.file\.\*|java\.nio\.channels\.\*|java\.nio\.file\.spi\.[\w.*]+)"""),
        Regex("""\b(kotlin\.io\.path\.[\w.*]+)"""),
        Regex("""\b(Path\.of)\s*\("""),
        // toAbsolutePath reads the working directory. A call, a property and a reference (`Path::toFile`) all count.
        Regex("""(?:\.|::)\s*(toFile|toAbsolutePath|toRealPath|toUri|openStream|fileSystem|getFileSystem|writeText|writeBytes)\b"""),
        Regex("""::\s*(readText|readBytes)\b"""),
    )

    /**
     * The standard library's `readText` and `readBytes` take nothing, or a charset. A function of ours with one
     * of those names and two arguments or more is not one of them.
     */
    private val FILE_READ = Regex("""\.\s*(readText|readBytes)\s*\(""")
    private const val FILE_READ_ARGUMENTS = 1

    private val CATCHES = listOf(Regex("""\b(catch)\s*[({]"""), Regex("""\b(runCatching)\b"""))

    private val IMPORT = Regex("""import\s+([^\s;]+).*""")
    private val PACKAGE = Regex("""package\s+([^\s;]+).*""")
    private val IMPORT_ALIAS = Regex("""import\s+([^\s;]+)\s+as\s+(\w+).*""")
    private val IMPORT_IN_CODE = Regex("""\bimport\s+([\w.*]+)(?:\s+as\s+(\w+))?""")
    private val HEADER_IN_CODE = Regex("""\b(?:import|package)\s+[\w.*]+""")
    private val TYPEALIAS = Regex("""\btypealias\s+(\w+)[^=\n]*=([^\n]*)""")
    private val NAME = Regex("""[A-Za-z_][\w.]*""")
    private val GUARD = Regex("""\sif\b""")
    private val TYPE_CHECK = Regex("""\bis\s+([A-Za-z_][\w.]*)""")
    private val CONSTRUCTOR_MODIFIERS =
        Regex("""(?:\s*(?:@[\w.]+|private|internal|protected|public|constructor)\b)*\s*""")
    private val WHEN = Regex("""\bwhen\b""")
    private val BRANCH_END = Regex("""[\n;}]""")
    private val BRANCH_NAME = Regex("""(?:!?is\s+)?([A-Za-z_][\w.]*)(?:<.*>)?""")
    private val DECLARATION = Regex("""\b(?:class|object|interface)\s+([A-Za-z_]\w*)""")
    private val ANONYMOUS_OBJECT = Regex("""\bobject(?=\s*:)""")
    private val LISTENER_TYPES = setOf("FlowListener", "StepEvidenceListener")
    private const val LISTENER_NAME_WHY = "a listener is in executor, in a file named *Listener.kt, so the listener rule reads it"
    private val SUPERTYPE_NAME = Regex("""[\w.]+""")
    private val EXPR_CASE = Regex("""\b(Literal|Script|TextTemplate)\b""")
    private val EXPR_OR_CASE = Regex("""\b(Expr|Literal|Script|TextTemplate)\b""")
    private const val YAML_TREE = "maestro3/loader/YamlTree.kt"
    private const val YAML_EXPR_WHY = "loader/YamlTree.kt reads YAML nodes, so it may read a value and may not name an Expr"
    private val EXPR_FIELD = Regex("""(?:\.|::)\s*(value|source|parts)\b""")
    private val TYPE_TEST_BEFORE = Regex("""\bis\s+$""")
    private val EVALUATOR_FILES =
        setOf("maestro3/commands/Expr.kt", "maestro3/commands/Evaluate.kt", "maestro3/commands/Describe.kt")

    /**
     * The names a file's folder does not allow, as `<path> imports <name>` for an import and
     * `<path> names <name> on line <n>` for a name written in full in the code. A name that one of the narrower
     * rules refuses has the reason after it.
     */
    fun importViolations(file: SourceFile): List<String> {
        if (!file.path.startsWith(MAESTRO3_FOLDER)) return emptyList()
        val folder = MAESTRO3_FOLDERS[file.path.removePrefix(MAESTRO3_FOLDER).substringBefore('/', missingDelimiterValue = "")]
            ?: return listOf("${file.path} is in a folder that has no import rule")
        val allowed = folder + FILE_ADMITS[file.path].orEmpty()
        val refusals = REFUSALS.filter { it.files.matches(file.path) }

        val used = importsOf(file.text).map { it to "${file.path} imports $it" } + namesInFull(file)
        return used.mapNotNull { (name, line) ->
            val refusal = refusals.firstOrNull { it.refuses(name) }
            if (refusal != null) "$line (${refusal.why})" else line.takeUnless { allowed.any { admits(it, name) } }
        }
    }

    /**
     * Each `typealias` under `maestro3/` whose right side names a device-core, Graal or YAML type. The alias
     * would be importable where the type is not. In a file that imports every name of such a package, no
     * `typealias` can be checked, so each one is refused.
     */
    fun aliasedLibraryTypes(file: SourceFile): List<String> {
        if (!file.path.startsWith(MAESTRO3_FOLDER)) return emptyList()
        val code = SourceText.withoutCommentsAndStrings(file.text)
        val imports = importsOf(file.text).filter { import -> LIBRARY_ROOTS.any { import.startsWith(it) } }
        val renamed = aliasesOf(file.text).filterKeys { it in imports }.values
        val importedNames = imports.map { it.substringAfterLast('.') } + renamed

        return TYPEALIAS.findAll(code)
            .filter { alias ->
                "*" in importedNames || NAME.findAll(alias.groupValues[2]).map { it.value }.any { name ->
                    name.substringBefore('.') in importedNames || LIBRARY_ROOTS.any { name.startsWith(it) }
                }
            }
            .map { line(file, "typealias ${it.groupValues[1]}", code, it.range.first, ALIAS_WHY) }
            .toList()
    }

    /**
     * Each class or object under `maestro3/` that is a `FlowListener` or a `StepEvidenceListener` and is not in
     * `executor/`, in a file named `*Listener.kt`. The listener rule knows a listener by that name, so a listener
     * anywhere else would not be read by it.
     */
    fun misnamedListeners(file: SourceFile): List<String> {
        if (!file.path.startsWith(MAESTRO3_FOLDER) || Regex(LISTENER_FILES).matches(file.path)) return emptyList()
        val code = SourceText.withoutCommentsAndStrings(file.text)

        val named = DECLARATION.findAll(code).map { Triple(it.range.first, it.groupValues[1], it.range.last + 1) }
        val unnamed = ANONYMOUS_OBJECT.findAll(code).map { Triple(it.range.first, "object", it.range.last + 1) }
        return (named + unnamed)
            .filter { (_, _, nameEnd) -> supertypesAt(code, nameEnd).any { it in LISTENER_TYPES } }
            .sortedBy { it.first }
            .map { (offset, name) -> line(file, name, code, offset, LISTENER_NAME_WHY) }
            .toList()
    }

    /** The folders and files directly under `src/main/kotlin` that are not the contract or one of the two executors. */
    fun unexpectedTopLevelEntries(names: List<String>): List<String> = names.filterNot { it in TOP_LEVEL_FOLDERS }

    /**
     * What a file writes that only the files of [CONFINED] may: building a `WorkspaceFiles`, a `FlowExecution`
     * or a `ScriptScope`, and setting `mentioningFile`. Each is `<path>: <what> on line <n> (<why>)`.
     *
     * A class's own declaration is not a use. A name imported under another name is not seen, and the alias
     * rule does not cover these names: this rule catches a slip, not an effort to get round it.
     */
    fun confinedUses(file: SourceFile): List<String> {
        if (!file.path.startsWith(MAESTRO3_FOLDER)) return emptyList()
        val code = SourceText.withoutCommentsAndStrings(file.text)
        return CONFINED
            .filterNot { confined -> confined.files.any { if (it.endsWith("/")) file.path.startsWith(it) else file.path == it } }
            .flatMap { confined -> confined.pattern.findAll(code).map { it.range.first to confined } }
            .sortedBy { it.first }
            .map { (offset, confined) -> line(file, confined.what, code, offset, confined.why) }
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
        val code = SourceText.withoutCommentsAndStrings(file.text)
        val reads = FILE_READ.findAll(code).filter { argumentsAt(code, it.range.last) <= FILE_READ_ARGUMENTS }
        val hits = firstGroups(code, FILE_ACCESS) + reads.mapNotNull { it.groups[1] }

        return hits.sortedBy { it.range.first }.map { line(file, it.value, code, it.range.first, FILES_WHY) }
    }

    /**
     * Each `catch` and `runCatching` in a file that [CATCH_ALLOWED] does not name, the `catch { }` of a coroutines
     * flow included. A `try` with only a `finally` is fine.
     */
    fun catchOutsideAllowedFiles(file: SourceFile): List<String> {
        val allowed = CATCH_ALLOWED.keys.any { if (it.endsWith("/")) file.path.startsWith(it) else file.path == it }
        if (!file.path.startsWith(MAESTRO3_FOLDER) || allowed) return emptyList()
        val code = SourceText.withoutCommentsAndStrings(file.text)
        return firstGroups(code, CATCHES).map { line(file, it.value, code, it.range.first, CATCH_WHY) }
    }

    /**
     * Each `when` that has an `else` branch beside a branch naming a member of a sealed family: `is X ->`,
     * `X ->`, `is A, is B ->`, a qualified `is Outer.X ->`, or any of these with a guard (`is X if ready ->`).
     * In a `when` with no subject, a branch names a member when its condition checks for one (`x is X ->`).
     * A `when` inside another is read on its own.
     *
     * A name is a member only when the file's imports or its own package lead to the family's package, so a
     * class of the same name from somewhere else is not taken for one. An import under another name counts
     * under that name only, and an import of the name itself wins over an import of every name in a package,
     * as it does for the compiler.
     *
     * @param families each member's simple name, and the package that declares it.
     */
    fun elseOverSealedFamily(file: SourceFile, families: Map<String, String>): List<String> {
        if (!file.path.startsWith(MAESTRO3_FOLDER)) return emptyList()
        val code = SourceText.withoutCommentsAndStrings(file.text)
        val imports = importsOf(file.text)
        val aliases = aliasesOf(file.text)
        val ownPackage = packageOf(file)

        return WHEN.findAll(code).flatMap { keyword ->
            val names = whenBody(code, keyword.range.last + 1)?.let { branchNames(it) }.orEmpty()
            val members = names.filter { isMember(it, families, Imports(imports, aliases), ownPackage) }
            val elseBeside = if ("else" in names) members else emptyList()
            elseBeside.map { line(file, "else beside $it in the when", code, keyword.range.first, ELSE_WHY) }
        }.toList()
    }

    /**
     * Each place outside the evaluator's three files that names a case of `Expr`. Every folder but the loader
     * may not name one at all.
     *
     * The loader may import a case under its own name and call its constructor, and nothing else. A value built
     * that way has an inferred type, which this rule cannot follow, so the loader may also not read a property
     * called `value`, `source` or `parts` of anything.
     *
     * `loader/YamlTree.kt` is the other way round. It reads YAML nodes, whose text is a property called `value`,
     * so it may read those three. In exchange it may not name `Expr` or a case of it at all, not even to
     * construct one.
     */
    fun exprReadOutsideEvaluator(file: SourceFile): List<String> {
        if (!file.path.startsWith(MAESTRO3_FOLDER) || file.path in EVALUATOR_FILES) return emptyList()
        val code = SourceText.withoutCommentsAndStrings(file.text)
        if (!file.path.startsWith("maestro3/loader/")) {
            return EXPR_CASE.findAll(code).map { line(file, it.value, code, it.range.first, EXPR_WHY) }.toList()
        }
        if (file.path == YAML_TREE) {
            return EXPR_OR_CASE.findAll(code).map { line(file, it.value, code, it.range.first, YAML_EXPR_WHY) }.toList()
        }

        val imports = IMPORT_IN_CODE.findAll(code).toList()
        val renamed = imports
            .filter { it.groupValues[2].isNotEmpty() && EXPR_CASE.matches(it.groupValues[1].substringAfterLast('.')) }
            .map { it.range.first to "${it.groupValues[1].substringAfterLast('.')} as ${it.groupValues[2]}" }
        val named = EXPR_CASE.findAll(code)
            .filterNot { name -> imports.any { name.range.first in it.range } || isConstruction(code, name.range) }
            .map { it.range.first to it.value }
        val read = EXPR_FIELD.findAll(code).map { it.range.first to ".${it.groupValues[1]}" }

        val hits = (renamed + named + read).sortedBy { it.first }
        return hits.map { (offset, what) -> line(file, what, code, offset, LOADER_EXPR_WHY) }
    }

    /**
     * The names [files] declare as a subtype of one of [parents], each with its file's package. A member
     * declared through an interface that is itself a member is found too. The tests build the families for
     * [elseOverSealedFamily] with this.
     */
    fun sealedFamilyMembers(files: List<SourceFile>, parents: Set<String>): Map<String, String> {
        var found = emptyMap<String, String>()
        do {
            val before = found.size
            found = files.fold(found) { all, file -> all + directMembers(file, parents + all.keys) }
        } while (found.size > before)
        return found
    }

    private fun directMembers(file: SourceFile, parents: Set<String>): Map<String, String> {
        val code = SourceText.withoutCommentsAndStrings(file.text)
        val ownPackage = packageOf(file)

        return DECLARATION.findAll(code)
            .filter { declaration -> supertypesAt(code, declaration.range.last + 1).any { it in parents } }
            .associate { it.groupValues[1] to ownPackage }
    }

    /**
     * The package a file at [path] has to declare: the root package plus its folders. A component folder of
     * `maestro3` with a hyphen in its name, which a package cannot have, drops it. No other folder does, so a
     * folder `con-tract` is not a second way into the package `contract`.
     */
    fun packageFor(path: String): String {
        val folders = path.split('/').dropLast(1)
        val isComponent = folders.size > 1 && folders[0] == "maestro3" && folders[1] in MAESTRO3_FOLDERS
        val names = folders.mapIndexed { index, folder -> if (index == 1 && isComponent) folder.replace("-", "") else folder }
        return (listOf(ROOT_PACKAGE) + names).joinToString(".")
    }

    private class Finding(val pattern: Regex, val what: String, val why: String)

    /** Names that the files matching [files] may not use, apart from those [except] admits. */
    private class Refusal(val files: Regex, val names: List<String>, val why: String, val except: List<String> = emptyList()) {
        fun refuses(name: String): Boolean {
            // An import of every name in a package brings in whatever is refused from that package.
            val everyNameIn = name.removeSuffix("*").takeIf { name.endsWith(".*") }
            val broughtIn = names.filter { everyNameIn != null && (it.startsWith(everyNameIn) || everyNameIn.startsWith(it)) }
            return (broughtIn.isNotEmpty() || names.any { admits(it, name) }) && except.none { admits(it, name) }
        }
    }

    private fun admits(entry: String, name: String): Boolean = when {
        entry.endsWith(".") -> name.startsWith(entry)
        '*' in entry -> Regex(entry.split('*').joinToString("""\w*""") { Regex.escape(it) } + """(\..*)?""").matches(name)
        else -> name == entry || name.startsWith("$entry.")
    }

    private fun line(file: SourceFile, what: String, code: String, offset: Int, why: String): String =
        "${file.path}: $what on line ${lineAt(code, offset)} ($why)"

    private fun lineAt(code: String, offset: Int): Int = code.take(offset).count { it == '\n' } + 1

    /** The first group of each match of each pattern. */
    private fun firstGroups(code: String, patterns: List<Regex>): List<MatchGroup> =
        patterns.flatMap { pattern -> pattern.findAll(code).mapNotNull { it.groups[1] } }.sortedBy { it.range.first }

    /** How many arguments the call whose opening bracket is at [open] has. */
    private fun argumentsAt(code: String, open: Int): Int {
        val arguments = SourceText.withoutNested(code.substring(open + 1, SourceText.closingOf(code, open)))
        return if (arguments.isBlank()) 0 else arguments.count { it == ',' } + 1
    }

    /**
     * The names of the guarded packages that a file writes out in full outside its `package` and `import`
     * lines, each with the line to report it by. A member reached through the name is part of what is found
     * (`org.graalvm.polyglot.Context.create`).
     */
    private fun namesInFull(file: SourceFile): List<Pair<String, String>> {
        val code = SourceText.withoutCommentsAndStrings(file.text)
        val header = HEADER_IN_CODE.findAll(code).map { it.range }.toList()

        return FULL_NAME.findAll(code)
            .filterNot { name -> header.any { name.range.first in it } }
            .map { it.value to "${file.path} names ${it.value} on line ${lineAt(code, it.range.first)}" }
            .toList()
    }

    /** Each import of a file that gives what it imports another name, as the imported name and the new one. */
    private fun aliasesOf(text: String): Map<String, String> =
        statementsOf(text).mapNotNull { IMPORT_ALIAS.matchEntire(it) }.associate { it.groupValues[1] to it.groupValues[2] }

    /** The names a file imports, without the `import` keyword or an alias. A line may hold several, with `;` between them. */
    private fun importsOf(text: String): List<String> =
        statementsOf(text).mapNotNull { statement -> IMPORT.matchEntire(statement)?.groupValues?.get(1) }

    /** The package a file declares, or the one its folder says when it declares none. */
    private fun packageOf(file: SourceFile): String =
        statementsOf(file.text).firstNotNullOfOrNull { statement -> PACKAGE.matchEntire(statement)?.groupValues?.get(1) }
            ?: packageFor(file.path)

    private fun statementsOf(text: String): List<String> =
        SourceText.withoutComments(text).lines().flatMap { it.split(';') }.map { it.trim() }

    /** The text between the braces of the `when` whose keyword ends at [from], or null when what follows is not a `when`. */
    private fun whenBody(code: String, from: Int): String? {
        val subject = SourceText.skipSpace(code, from)
        val open = if (code.getOrNull(subject) == '(') SourceText.skipSpace(code, SourceText.closingOf(code, subject) + 1) else subject
        if (code.getOrNull(open) != '{') return null
        return code.substring(open + 1, SourceText.closingOf(code, open))
    }

    /**
     * What the branches of a `when` name, `else` included: a branch that is a plain name once its guard is
     * taken off, and every type a branch checks for with `is`. A branch such as a string or `in 1..3` gives
     * nothing.
     */
    private fun branchNames(body: String): List<String> {
        val flat = SourceText.withoutNested(body)
        val arrows = Regex("->").findAll(flat).map { it.range }.toList()

        return arrows.flatMapIndexed { index, arrow ->
            val sinceLastBranch = flat.substring(if (index == 0) 0 else arrows[index - 1].last + 1, arrow.first)
            conditionOf(sinceLastBranch).split(',').flatMap { condition ->
                val plain = BRANCH_NAME.matchEntire(condition.split(GUARD).first().trim())?.groupValues?.get(1)
                (listOfNotNull(plain) + TYPE_CHECK.findAll(condition).map { it.groupValues[1] }).distinct()
            }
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

    /** What a file imports, and the other names it gives some of it. */
    private class Imports(val names: List<String>, val aliases: Map<String, String>) {
        /** The imports that bring in [name] itself, under its own name or as another name for something. */
        fun of(name: String): List<String> =
            names.filter { !it.endsWith(".*") && (aliases[it] ?: it.substringAfterLast('.')) == name }
    }

    private fun isMember(name: String, families: Map<String, String>, imports: Imports, ownPackage: String): Boolean {
        val first = name.substringBefore('.')
        val explicit = imports.of(first)
        // `CrashFailure`, imported as another name for `AppCrashed`, is looked up as `AppCrashed`.
        val declared = explicit.firstOrNull()?.let { it.substringAfterLast('.') + name.removePrefix(first) } ?: name
        val familyPackage = families[declared.substringAfterLast('.')] ?: return false
        if (explicit.isNotEmpty()) return explicit.any { it.startsWith("$familyPackage.") }

        return ownPackage == familyPackage ||
            name.startsWith("$familyPackage.") ||
            imports.names.any { it.startsWith("$familyPackage.") && it.endsWith(".*") }
    }

    /** The simple names of the supertypes of the declaration whose name ends at [from]. */
    private fun supertypesAt(code: String, from: Int): List<String> {
        var at = SourceText.skipSpace(code, from)
        if (code.getOrNull(at) == '<') at = SourceText.closingOf(code, at) + 1
        // `private constructor`, `@JvmOverloads internal constructor`
        at = (CONSTRUCTOR_MODIFIERS.matchAt(code, at)?.range?.last ?: (at - 1)) + 1
        if (code.getOrNull(at) == '(') at = SourceText.skipSpace(code, SourceText.closingOf(code, at) + 1)
        if (code.getOrNull(at) != ':') return emptyList()

        val flat = SourceText.withoutNested(code.substring(at + 1).substringBefore('{'))
        val lines = flat.lines()
        val last = lines.indices.firstOrNull { !lines[it].trim().endsWith(",") && lines[it].isNotBlank() } ?: lines.lastIndex
        return lines.take(last + 1).joinToString(" ").split(',')
            .mapNotNull { SUPERTYPE_NAME.find(it)?.value?.substringAfterLast('.') }
    }

    /** Whether the name at [name] is a constructor call, and not a type that is matched on. */
    private fun isConstruction(code: String, name: IntRange): Boolean {
        var open = SourceText.skipSpace(code, name.last + 1)
        if (code.getOrNull(open) == '<') open = SourceText.skipSpace(code, SourceText.closingOf(code, open) + 1)
        return code.getOrNull(open) == '(' && !TYPE_TEST_BEFORE.containsMatchIn(code.substring(0, name.first))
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
