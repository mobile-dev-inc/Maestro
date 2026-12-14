package maestro.cli.cloud

import maestro.cli.engine.FlowPlan
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path

/** The flows of an upload and the files they use, as the one archive Maestro Cloud takes. */
internal object WorkspaceArchive {

    /**
     * Writes [workspace] to [out]: its files, each at its place under its root, and its configuration as
     * `config.yaml` at the top. Which files those are, and what the configuration says, are the engine's to
     * tell.
     */
    fun write(workspace: FlowPlan.Workspace, out: Path) {
        val archive = URI.create("jar:${out.toUri()}")
        FileSystems.newFileSystem(archive, mapOf("create" to "true")).use { zip ->
            workspace.files.forEach { file ->
                val entry = zip.getPath(workspace.root.relativize(file).toString())
                entry.parent?.let { Files.createDirectories(it) }
                Files.copy(file, entry)
            }
        }
        val config = workspace.config ?: return
        FileSystems.newFileSystem(archive, mapOf("create" to "false")).use { zip ->
            Files.writeString(zip.getPath("config.yaml"), config)
        }
    }
}
