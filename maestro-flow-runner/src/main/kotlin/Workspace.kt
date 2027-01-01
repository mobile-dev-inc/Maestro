package maestro.flowrunner

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FlowExecutor
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.InvalidFlowException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.PathMatcher
import kotlin.io.path.absolutePathString
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.notExists
import kotlin.io.path.pathString
import kotlin.io.path.readText

/**
 * A folder of flow files. It finds flow files and makes [FlowFile]s, which all name this folder as their
 * workspace root. It has no settings of its own: what a suite should hold is said by a [FlowSuiteConfig].
 *
 * @param root the workspace's root folder.
 */
class Workspace(root: Path) {

    /** The workspace's root folder, as an absolute path with no `.` or `..` segment. */
    val root: Path = root.toAbsolutePath().normalize()

    /**
     * Where the workspace's config file is: `config.yaml` at the root, or `config.yml` when there is no
     * `config.yaml`, or null when there is neither. The workspace does not read the file. A client that wants
     * it applied passes it to [FlowSuiteConfig.fromFile].
     */
    val configFile: Path?
        get() = CONFIG_FILE_NAMES.map { root.resolve(it) }.firstOrNull { it.exists() }

    /**
     * Makes the suite a config asks for. It is called "load" because it fully loads every candidate flow
     * with [FlowExecutor.readFlow]: a flow's tags and name are inside the flow, so nothing can be selected
     * without reading it. The flows that pass the globs are all read before tags select among them, so a
     * flow that does not load fails the call even when its tags would not have selected it. A flow the globs
     * leave out is never read.
     *
     * A flow can be found twice: as a file in [within] that is also inside a directory in [within], or
     * inside two directories in [within] when one holds the other. It is read once, and it is in the suite
     * as many times as it was found, unless the execution order names it (see [order]).
     *
     * @param config the suite that is wanted.
     * @param executor reads each candidate flow. Only [FlowInfo.name] and [FlowInfo.tags] are used.
     * @param within narrows where flows are taken from: files, directories or both, all inside the
     * workspace. The default is the whole workspace. A directory is searched, and [FlowSuiteConfig.flows]
     * is matched relative to it. A file is taken as it is, whatever the globs say. When [within] is exactly
     * one file, that file is the suite and nothing of [config] is applied.
     * @throws InvalidFlowsException when a flow does not load. It holds every flow that does not.
     * @throws FlowSuiteLoadException when a path in [within] does not exist or is outside the workspace,
     * when no flow is found or selected, or when the execution order cannot be followed.
     */
    fun loadFlowSuite(config: FlowSuiteConfig, executor: FlowExecutor<*>, within: List<Path> = listOf(root)): FlowSuite {
        val flowFiles = findFlowFiles(config.flows, within, config.file)
        val flows = readFlows(flowFiles, executor)
        if (isOneFile(within)) return FlowSuite(otherFlows = flowFiles)
        val selected = filterByTags(flowFiles, flows, config.includeTags, config.excludeTags)
        return order(selected, flows, config.executionOrder)
    }

    /**
     * The candidate flows, in the order they were found: the files in [within] first, then what each
     * directory in [within] holds. A file found twice is listed twice.
     *
     * @param configFile the file the config was read from, which is never a flow, whatever it is called.
     */
    private fun findFlowFiles(globs: List<String>, within: List<Path>, configFile: Path?): List<FlowFile> {
        val paths = absolute(within)
        paths.firstOrNull { it.notExists() }?.let {
            throw FlowSuiteLoadException("Flow path does not exist: ${it.absolutePathString()}")
        }
        paths.firstOrNull { !it.normalize().startsWith(root) }?.let {
            throw FlowSuiteLoadException("Flow path is outside the workspace: ${it.absolutePathString()} is not inside $root")
        }
        if (isOneFile(within)) return paths.map(::flowFile)

        val (files, directories) = paths.partition { it.isRegularFile() }
        val namedFlowFiles = files.filter { isFlowFile(it, configFile) }
        val flowFilesInDirectories = directories.flatMap { directory ->
            Files.walk(directory).use { found -> found.filter { isFlowFile(it, configFile) }.toList() }
        }
        if (namedFlowFiles.isEmpty() && flowFilesInDirectories.isEmpty()) {
            throw FlowSuiteLoadException(
                """
                Flow directories do not contain any Flow files: ${directories.joinToString(", ") { it.absolutePathString() }}
                """.trimIndent(),
            )
        }
        // A file named in `within` is taken whatever the globs say. The globs choose among the files found in directories.
        val flowFiles = namedFlowFiles + matchingGlobs(flowFilesInDirectories, globs, directories)
        if (flowFiles.isEmpty()) throw noFlowMatchesGlobs(globs, directories)
        return flowFiles.map(::flowFile)
    }

    private fun matchingGlobs(flowFiles: List<Path>, globs: List<String>, directories: List<Path>): List<Path> {
        val positiveGlobs = globs.filter { !it.startsWith("!") }
        val negativeGlobs = globs.filter { it.startsWith("!") }.map { it.removePrefix("!") }
        if (positiveGlobs.isEmpty() && negativeGlobs.isNotEmpty()) throw onlyNegativeGlobs(negativeGlobs)

        // Each glob is matched relative to each directory, so one glob can select files in all of them.
        fun matchers(patterns: List<String>): List<PathMatcher> = patterns.flatMap { glob ->
            directories.map {
                it.fileSystem.getPathMatcher(escapeSeparators("glob:${it.pathString}${it.fileSystem.separator}$glob"))
            }
        }
        val positiveMatchers = matchers(positiveGlobs)
        val negativeMatchers = matchers(negativeGlobs)

        return flowFiles.filter { path ->
            positiveMatchers.any { it.matches(path) } && negativeMatchers.none { it.matches(path) }
        }
    }

    /**
     * Reads every flow, and throws once all of them have been tried, so the exception holds every flow that
     * does not load. A file listed twice is read once.
     */
    private fun readFlows(flowFiles: List<FlowFile>, executor: FlowExecutor<*>): Map<FlowFile, FlowInfo> {
        val flows = LinkedHashMap<FlowFile, FlowInfo>()
        val broken = LinkedHashMap<FlowFile, List<Diagnostic>>()
        flowFiles.distinct().forEach { flowFile ->
            try {
                flows[flowFile] = executor.readFlow(flowFile)
            } catch (e: InvalidFlowException) {
                broken[flowFile] = e.diagnostics
            }
        }
        if (broken.isNotEmpty()) throw InvalidFlowsException(broken)
        return flows
    }

    /** Whether [within] is one regular file and nothing else. Such a file is the whole suite. */
    private fun isOneFile(within: List<Path>): Boolean = absolute(within).singleOrNull()?.isRegularFile() == true

    /** The paths made absolute, each once. */
    private fun absolute(paths: List<Path>): List<Path> = paths.map { it.toAbsolutePath() }.distinct()

    private fun flowFile(path: Path) = FlowFile(path = path, workspaceRoot = root)

    private companion object {
        val CONFIG_FILE_NAMES = listOf("config.yaml", "config.yml")
    }
}

/**
 * Whether a file found in a workspace is a candidate flow: a YAML file that is not a workspace config. A
 * config is the file the suite's config was read from, a file named `config`, or one that is shaped like a
 * config, so a second config file kept beside the flows is not taken for a flow.
 */
private fun isFlowFile(path: Path, configFile: Path?): Boolean {
    if (!path.isRegularFile()) return false
    if (path.absolutePathString() == configFile?.absolutePathString()) return false
    val extension = path.extension
    if (extension != "yaml" && extension != "yml") return false
    if (path.nameWithoutExtension == "config") return false
    return !isShapedLikeWorkspaceConfig(path)
}

/**
 * A file is shaped like a workspace config when it is one YAML document whose top-level keys are all keys a
 * workspace config has. A flow has a `---` line between its config and its commands, so a file with one is
 * a flow. A file that cannot be read as keys and values is not a config either.
 */
private fun isShapedLikeWorkspaceConfig(path: Path): Boolean {
    val keys = try {
        val content = path.readText()
        if (content.contains("\n---")) return false
        YAML.readValue(content, Map::class.java)?.keys
    } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") _: Exception) {
        // Whatever goes wrong, the file is not a config. If it is not a flow either, the executor says so when it loads it.
        null
    }
    return keys != null && keys.all { it in WORKSPACE_CONFIG_KEYS }
}

private val YAML = ObjectMapper(YAMLFactory())

/** The top-level keys a workspace config file may have. The runner reads the first four and ignores the rest. */
private val WORKSPACE_CONFIG_KEYS = setOf(
    "flows",
    "includeTags",
    "excludeTags",
    "executionOrder",
    "baselineBranch",
    "notifications",
    "disableRetries",
    "platform",
    "testOutputDir",
)

private fun onlyNegativeGlobs(negativeGlobs: List<String>): FlowSuiteLoadException {
    val exampleFlows = (listOf("*") + negativeGlobs.map { "!$it" })
        .joinToString("\n") { "  - \"$it\"" }
    return FlowSuiteLoadException(
        """
        |Flow inclusion patterns contain only negation patterns, so no Flows would match:
        |${toYamlListString(negativeGlobs.map { "!$it" })}
        |
        |Add a positive pattern to select the Flows to run. For example, to run all Flows except the negated ones:
        |
        |flows:
        |$exampleFlows
        """.trimMargin(),
    )
}

private fun noFlowMatchesGlobs(globs: List<String>, directories: List<Path>): FlowSuiteLoadException =
    if ("*" == globs.singleOrNull()) {
        FlowSuiteLoadException(
            """
            Top-level directories do not contain any Flows: ${directories.joinToString(", ") { it.absolutePathString() }}
            To configure Maestro to run Flows in subdirectories, check out the following resources:
              * https://maestro.mobile.dev/cli/test-suites-and-reports#inclusion-patterns
              * https://blog.mobile.dev/maestro-best-practices-structuring-your-test-suite-54ec390c5c82
            """.trimIndent(),
        )
    } else {
        FlowSuiteLoadException(
            """
            |Flow inclusion pattern(s) did not match any Flow files:
            |${toYamlListString(globs.filter { !it.startsWith("!") })}
            """.trimMargin(),
        )
    }

internal fun toYamlListString(strings: List<String>): String = strings.joinToString("\n") { "- $it" }

/** A glob reads `\` as an escape, so a Windows path's separators are doubled before it is made into one. */
private fun escapeSeparators(glob: String): String = glob.replace("\\", "\\\\")
