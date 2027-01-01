package maestro.flowexecutor.conformance

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import maestro.utils.artifacts.ArtifactEntry
import maestro.utils.artifacts.ArtifactManifest
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest

/** What the suite reads from disk: an execution's output directory and its workspace. */
object Bundle {
    const val MANIFEST = "manifest.json"

    /**
     * The Kotlin module fills in what the shared writer leaves out (no `entries`, no `metadata`) from the
     * types' defaults. Unknown properties are ignored, because the file starts with `$schema`. An unknown
     * `kind` still fails the read: a kind is in the contract's golden file before an executor writes it.
     */
    private val mapper = jacksonObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

    /** `manifest.json` in [outputDir], read as the contract's type. Properties the type lacks, such as `$schema`, are ignored. */
    fun readManifest(outputDir: Path): ArtifactManifest = mapper.readValue(outputDir.resolve(MANIFEST).toFile())

    /** Every regular file under [dir], at any depth, as a path relative to it with `/` between segments. */
    fun filesIn(dir: Path): Set<String> {
        if (!Files.isDirectory(dir)) return emptySet()
        return Files.walk(dir).use { paths ->
            paths.filter { Files.isRegularFile(it) }.map { dir.relativize(it).joinToString("/") }.toList().toSet()
        }
    }

    /** The files [manifest] lists: an entry with no count is its own path, an entry with a count is every file under its folder. */
    fun listedFiles(outputDir: Path, manifest: ArtifactManifest): Set<String> =
        manifest.entries.flatMap { entry ->
            if (entry.count == null) {
                listOf(entry.relativePath)
            } else {
                filesIn(outputDir.resolve(entry.relativePath)).map { "${entry.relativePath}/$it" }
            }
        }.toSet()

    /**
     * Every file and directory under [root], at any depth, by its path relative to it with `/` between
     * segments: a file as its size and a hash of its bytes, a directory as the word. Two snapshots are equal
     * when nothing was added, removed or changed, and a difference reads as paths and sizes, not as bytes.
     */
    fun snapshot(root: Path): Map<String, String> =
        Files.walk(root).use { paths ->
            paths.filter { it != root }.toList().associate { path ->
                root.relativize(path).joinToString("/") to if (Files.isDirectory(path)) "directory" else describe(Files.readAllBytes(path))
            }
        }

    private fun describe(bytes: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return "file, ${bytes.size} bytes, sha256 ${hash.take(HASH_CHARACTERS)}"
    }

    private const val HASH_CHARACTERS = 16

    /** Whether a manifest path points out of the folder it is relative to: it is absolute, or one of its segments is `..`. */
    fun leavesItsFolder(relativePath: String): Boolean =
        relativePath.startsWith("/") || Paths.get(relativePath).isAbsolute || relativePath.split('/', '\\').any { it == ".." }

    /**
     * Everything under [dir], at any depth, whose real path is not inside [dir]'s real path, as paths relative
     * to it: a symbolic link to a file or a folder somewhere else, or a link that leads nowhere. Links are not
     * followed, so what is behind a link to a folder is not looked at.
     */
    fun pathsThatLeave(dir: Path): Set<String> {
        val realDir = dir.toRealPath()
        return Files.walk(dir).use { paths ->
            paths.filter { it != dir }
                .filter { path -> runCatching { path.toRealPath() }.getOrNull()?.startsWith(realDir) != true }
                .map { dir.relativize(it).joinToString("/") }
                .toList()
                .toSet()
        }
    }

    /** The entry of [manifest] that lists the file at [relativePath]: its own entry, or the entry of a folder it is under. */
    fun entryListing(manifest: ArtifactManifest, relativePath: String): ArtifactEntry? =
        manifest.entries.firstOrNull { entry ->
            if (entry.count == null) entry.relativePath == relativePath else relativePath.startsWith("${entry.relativePath}/")
        }
}
