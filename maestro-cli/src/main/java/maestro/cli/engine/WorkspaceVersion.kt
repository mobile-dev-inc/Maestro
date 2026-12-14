package maestro.cli.engine

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import maestro.cli.CliError
import java.io.File
import java.nio.file.Path

/**
 * Finds which version of Maestro a set of flows is written for, which decides the engine that runs them.
 *
 * A workspace says so in its `config.yaml`: `version: 3` means Maestro 3. A workspace that says anything
 * else, or nothing, is Maestro 2, and so is a flow that belongs to no workspace.
 *
 * The workspace of a flow is found by looking for `config.yaml` in the flow's folder and then in each folder
 * above it. The nearest one decides. The search stops at the top of a git repository, so a `config.yaml`
 * outside the project is never read.
 */
internal object WorkspaceVersion {

    /** What a workspace is when its config doesn't say. */
    const val DEFAULT = 2

    private val CONFIG_NAMES = listOf("config.yaml", "config.yml")
    private val yaml by lazy { ObjectMapper(YAMLFactory()) }

    /** A [version], and the config file that decided it. [config] is null when no config was found. */
    class Found(val version: Int, val config: Path?)

    /**
     * The version [flows] are written for. Each of [flows] is a flow file or a folder of them.
     *
     * [config] is the file given with `--config`. It replaces the workspace's own config, so when it is given
     * it decides for every flow.
     *
     * Throws [CliError] when the flows are of different versions: one run uses one engine.
     */
    fun of(flows: Collection<File>, config: File? = null): Found {
        if (config != null) return read(config.toPath())

        val found = flows.map { flow -> flow to (configFor(flow)?.let(::read) ?: Found(DEFAULT, null)) }
        if (found.map { it.second.version }.distinct().size > 1) {
            val lines = found.sortedByDescending { it.second.version }.joinToString("\n") { (flow, version) ->
                val because = if (version.version == DEFAULT) "" else " (`version: ${version.version}` in ${version.config})"
                "  Maestro ${version.version}: $flow$because"
            }
            throw CliError("These flows are written for different versions of Maestro, and one run takes one version:\n$lines\nRun them separately.")
        }
        return found.firstOrNull()?.second ?: Found(DEFAULT, null)
    }

    /** The workspace config that applies to [flow], a flow file or a folder: the nearest one at or above it. */
    fun configFor(flow: File): Path? {
        val start = flow.absoluteFile.normalize()
        var dir: File? = if (start.isDirectory) start else start.parentFile
        while (dir != null) {
            CONFIG_NAMES.map { dir!!.resolve(it) }.firstOrNull { it.isFile }?.let { return it.toPath() }
            // A workspace doesn't reach beyond the repository it is in.
            if (dir.resolve(".git").exists()) return null
            dir = dir.parentFile
        }
        return null
    }

    /**
     * What [config] says. A config that can't be read as YAML says nothing here: the engine that is asked to
     * use it reports what is wrong with it.
     */
    private fun read(config: Path): Found {
        val declared = runCatching { yaml.readTree(config.toFile())?.get("version")?.asText() }.getOrNull()
        // "3", and also "3.0" or "3.1": the major version is what picks the engine.
        val major = declared?.trim()?.substringBefore('.')?.toIntOrNull()
        return Found(if (major == 3) 3 else DEFAULT, config)
    }
}
