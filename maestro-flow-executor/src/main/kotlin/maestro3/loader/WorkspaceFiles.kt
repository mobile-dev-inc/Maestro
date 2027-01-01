package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.maestro3.commands.MentioningFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * The files of one workspace. It is the only code that resolves a path a flow or a script writes, and the only
 * code that reads a file of the workspace. A path that lands outside the workspace root is never read, a
 * symbolic link inside the root that points outside it included.
 *
 * A path is always resolved from the file that mentions it. Nothing is read by a bare path: [read] takes what
 * [resolve] gave, and [readBytes] takes a file this class marked as the one that mentions.
 *
 * Paths are compared as real paths: the root and the path are both followed through every symbolic link
 * first. Making one reads nothing: the root is looked at each time a path is resolved. Everything goes through
 * the filesystem the paths belong to, which need not be the default one.
 *
 * @param root the workspace root.
 */
internal class WorkspaceFiles(private val root: Path) {

    /**
     * Where [reference] leads. A path that is not relative is taken as it is, and it is still held to the root.
     * Text the filesystem cannot take as a path leads nowhere.
     *
     * @param from the file that mentions it. It need not be a file on disk: unsaved text has a path too.
     * @param reference the path as written.
     */
    fun resolve(from: Path, reference: String): Resolved =
        try {
            held(from.resolveSibling(reference))
        } catch (_: InvalidPathException) {
            Resolved.Missing
        }

    /**
     * Where the top-level flow file is, which no file mentions. Its path is held to the root like any other,
     * so this is also what rejects a flow file outside the workspace.
     */
    fun resolve(flowFile: Path): Resolved = held(flowFile)

    /** The one check every path goes through: it is followed through every link and held to the root. */
    private fun held(candidate: Path): Resolved {
        val real = realPath(candidate.normalize())
        return when {
            !real.startsWith(realPath(root.normalize())) -> Resolved.Outside
            Files.isRegularFile(real) -> Checked(real)
            else -> Resolved.Missing
        }
    }

    /**
     * The file [inside] as a command or a problem names it: its real place inside the workspace, joined to the
     * root as the caller gave it. A real path need not be under that root, because the root can be reached
     * through a link, and a client makes the file relative to the root it passed.
     */
    fun reported(inside: Resolved.Inside): Path = root.resolve(realPath(root.normalize()).relativize(inside.realPath))

    /** The text of a file [resolve] found inside the workspace, or null when it cannot be read. */
    fun read(inside: Resolved.Inside): String? =
        try {
            Files.readString(inside.realPath)
        } catch (_: IOException) {
            null
        }

    /** [file] as the file that mentions a path, for a script to carry to [readBytes] without being able to open it. */
    fun mentioningFile(file: Path): MentioningFile = Mentioning(file)

    /**
     * The bytes of the file [reference] leads to, or null when it is missing, outside the workspace or cannot
     * be read, or when [from] was not made by [mentioningFile].
     *
     * @param from the file that mentions it.
     * @param reference the path as written.
     */
    fun readBytes(from: MentioningFile, reference: String): ByteArray? {
        val mentions = from as? Mentioning ?: return null
        return when (val found = resolve(mentions.file, reference)) {
            is Resolved.Inside ->
                try {
                    Files.readAllBytes(found.realPath)
                } catch (_: IOException) {
                    null
                }
            Resolved.Outside, Resolved.Missing -> null
        }
    }

    /**
     * [path] with every symbolic link followed. Where nothing is there, the links are followed as far as the
     * path exists and the rest is kept as written, so a path that is not there can still be placed inside the
     * root or outside it.
     */
    private fun realPath(path: Path, existing: Path = path): Path =
        try {
            existing.toRealPath().resolve(existing.relativize(path))
        } catch (_: IOException) {
            existing.parent?.let { realPath(path, it) } ?: path
        }
}

/** Where a path that a flow or a script writes leads. */
internal sealed interface Resolved {
    /**
     * A file inside the workspace. Only [WorkspaceFiles] makes one, so holding one means the check was made.
     *
     * @property realPath the file's path with every symbolic link followed.
     */
    sealed interface Inside : Resolved {
        val realPath: Path
    }

    /** The path lands outside the workspace root. */
    data object Outside : Resolved

    /** There is no file there. */
    data object Missing : Resolved
}

/** The one [Resolved.Inside]. It is private, so no other file can make one. */
private data class Checked(override val realPath: Path) : Resolved.Inside

/** The one [MentioningFile]. It is private, so no other file can read the path in it. */
private data class Mentioning(val file: Path) : MentioningFile
