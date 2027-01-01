package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.maestro3.commands.MentioningFile
import java.nio.file.Files
import java.nio.file.Path

/**
 * The files of one workspace. It is the only code that resolves a path a flow or a script writes, and the only
 * code that reads a file of the workspace. A path that lands outside the workspace root is never read, a
 * symbolic link inside the root that points outside it included.
 *
 * A path is always resolved from the file that mentions it. Nothing is read by a bare path: [read] takes what
 * [resolve] gave, and [readBytes] takes a file this class marked as the one that mentions.
 *
 * Not built yet: a path is not held to the workspace root, so nothing is reported as outside it, and
 * [readBytes] reads nothing.
 *
 * @param root the workspace root.
 */
// Not built yet. The signatures are the final ones.
@Suppress("UnusedPrivateProperty", "UnusedParameter", "FunctionOnlyReturningConstant")
internal class WorkspaceFiles(root: Path) {

    /**
     * Where [reference] leads.
     *
     * The top-level flow file, which no file mentions, is found the same way: `resolve(from = flowFile.path,
     * reference = flowFile.path.toString())`. A path that is not relative is taken as it is, and it is still
     * held to the root, so this is also what rejects a flow file outside the workspace. There is no other read.
     *
     * @param from the file that mentions it. It need not be a file on disk: unsaved text has a path too.
     * @param reference the path as written.
     */
    fun resolve(from: Path, reference: String): Resolved {
        val candidate = from.resolveSibling(reference).normalize()
        return if (Files.isRegularFile(candidate)) Checked(candidate.toRealPath()) else Resolved.Missing
    }

    /** The text of a file [resolve] found inside the workspace, or null when it cannot be read. */
    fun read(inside: Resolved.Inside): String? = Files.readString(inside.realPath)

    /** [file] as the file that mentions a path, for a script to carry to [readBytes] without being able to open it. */
    fun mentioningFile(file: Path): MentioningFile = Mentioning(file)

    /**
     * The bytes of the file [reference] leads to, or null when it is missing, outside the workspace or cannot
     * be read, or when [from] was not made by [mentioningFile].
     *
     * @param from the file that mentions it.
     * @param reference the path as written.
     */
    fun readBytes(from: MentioningFile, reference: String): ByteArray? = null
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
