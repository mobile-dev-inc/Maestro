package maestro.flowexecutor.contract

import java.nio.file.Path

/**
 * What an executor is handed: a flow's location in a workspace, and optionally its text.
 *
 * Creating a flow file reads nothing from disk.
 *
 * A flow file is always a location in a workspace. [text] is for text that is not saved at that location,
 * such as inline flow text or an unsaved editor buffer. References in it resolve from [path] like any other
 * flow's, and [path] need not exist.
 *
 * The caller always says what the workspace root is, and every executor enforces it. No executor guesses a
 * root. A path outside the root is not rejected when the flow file is created. Every method then reports
 * it as it reports any flow that does not load.
 *
 * @property path the flow's absolute path. Relative references in the flow resolve from here. It is a real
 * path on disk, because an executor may read subflows and scripts by path.
 * @property workspaceRoot the root of the workspace the flow belongs to. References in the flow must land
 * inside it. An executor compares by real path: it resolves both the root and the reference through
 * symbolic links before it compares them, so a link inside the workspace that points outside it is rejected.
 * @property text when null, the executor reads the file at [path]. When set, the executor uses this text in
 * place of the file's.
 */
data class FlowFile(
    val path: Path,
    val workspaceRoot: Path,
    val text: String? = null,
)

/**
 * The flow's id: its path relative to the workspace root, with `/` between segments. Every [FlowEvent]
 * carries it as `flowId`.
 *
 * The id names the flow, not one execution of it. A runner that retries a flow, or runs it on two devices,
 * tells the executions apart itself.
 *
 * Both paths are normalized first, so `.` and `..` segments do not appear in the id. For a path outside the
 * workspace root, the id is the normalized absolute path. Reading the id touches no file.
 */
val FlowFile.id: String
    get() {
        val root = workspaceRoot.normalize()
        val normalized = path.normalize()
        return if (normalized.startsWith(root)) {
            root.relativize(normalized).joinToString("/")
        } else {
            path.toAbsolutePath().normalize().toString()
        }
    }
