package maestro.cli.util

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * Finds the workspace a run belongs to from the flow files and folders it was asked to run. A flow may only
 * refer to files inside its workspace's root.
 */
object WorkspaceRoot {

    private val CONFIG_FILE_NAMES = listOf("config.yaml", "config.yml")

    /**
     * The root for a run of [paths].
     *
     * - One folder is the root itself.
     * - One file's root is the nearest folder above it that holds a `config.yaml`. Without one it is
     *   [workingDirectory] when the file is inside it, and otherwise the file's own folder.
     * - For several paths, the same steps are followed from the folder that contains them all.
     *
     * @param paths the files and folders to run. At least one.
     */
    fun of(paths: List<Path>, workingDirectory: Path = WorkingDirectory.baseDir.toPath()): Path {
        val absolute = paths.map { it.toAbsolutePath().normalize() }
        absolute.singleOrNull()?.takeIf { it.isDirectory() }?.let { return it }

        val folder = absolute
            .map { if (it.isDirectory()) it else it.parent ?: it }
            .reduce(::commonFolder)
        val cwd = workingDirectory.toAbsolutePath().normalize()
        return generateSequence(folder) { it.parent }.firstOrNull(::hasConfig)
            ?: cwd.takeIf { folder.startsWith(it) }
            ?: folder
    }

    /**
     * The config file that applies to a run of [paths] when none is named: the `config.yaml`, or else the
     * `config.yml`, of the first folder among [paths] that has one. Null when no folder has one, and so for
     * a run of files only.
     */
    fun configFileIn(paths: List<Path>): Path? =
        paths.filter { it.isDirectory() }.firstNotNullOfOrNull(::configFileOf)

    private fun configFileOf(folder: Path): Path? = CONFIG_FILE_NAMES.map { folder.resolve(it) }.firstOrNull { it.exists() }

    private fun hasConfig(folder: Path): Boolean = configFileOf(folder) != null

    /** The deepest folder that both [a] and [b] are inside, or are. */
    private fun commonFolder(a: Path, b: Path): Path {
        var common = a
        while (!b.startsWith(common)) common = common.parent ?: return a.root
        return common
    }
}
