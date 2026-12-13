package maestro.cli.runner

import maestro.cli.util.EnvUtils
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Where a run of `maestro test` keeps its files: a folder of its own, named for when the run started, unless
 * the user asked for the files as they are, without a folder for each run ([flatten]).
 *
 * The folder is known in two steps. [logs] is known from the start, and is where the engine keeps its log.
 * Where the files of the flows go, [folder], waits for the flows to be known: a workspace may say where it
 * wants them.
 */
internal class TestOutput(
    /** What `--debug-output` named. */
    private val debugOutput: String?,
    private val flatten: Boolean,
    now: LocalDateTime = LocalDateTime.now(),
    /** Where Maestro keeps what it writes down, and the folder a run's files go to when they are given no folder. */
    private val stateHome: Path = EnvUtils.xdgStateHome(),
    private val home: String = System.getProperty("user.home"),
) {
    private val runName = RUN_NAME.format(now)

    /** The folder for the engine's log, made if it is not there. */
    val logs: Path by lazy { folder(testOutputDir = null) }

    /**
     * The folder for the files of the flows, made if it is not there. [testOutputDir] is where the user or the
     * workspace wants them, when either said.
     */
    fun folder(testOutputDir: Path?): Path {
        val folder = when {
            flatten -> Paths.get(debugOutput ?: home)
            testOutputDir != null -> testOutputDir.resolve(runName)
            debugOutput != null -> Paths.get(debugOutput, ".maestro", "tests", runName)
            else -> stateHome.resolve("tests").resolve(runName)
        }
        if (!Files.exists(folder)) Files.createDirectories(folder)
        return folder
    }

    companion object {
        private val RUN_NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss")

        private const val MAX_FILE_NAME_BYTES = 255

        // "-" and 8 hex characters of the hash of the flow's name
        private const val FLOW_NAME_HASH_LENGTH = 8
        private const val HASH_SUFFIX_BYTES = 1 + FLOW_NAME_HASH_LENGTH

        // "-shard-NN": fewer than 100 shards
        private const val SHARD_SUFFIX_BYTES = 7 + 2

        // "-NN", which tells flows of one name apart: fewer than 100 of them in a run
        private const val COLLISION_SUFFIX_BYTES = 1 + 2

        private const val FLOW_NAME_MAX_BYTES =
            MAX_FILE_NAME_BYTES - HASH_SUFFIX_BYTES - SHARD_SUFFIX_BYTES - COLLISION_SUFFIX_BYTES

        /**
         * Makes the folder for the files of one flow, in [folder]: the flow's name, then `-shard-N` when the
         * run is spread over devices, then `-N` when a flow of that name already has a folder.
         */
        fun flowFolder(folder: Path, flowName: String, shardIndex: Int? = null): Path {
            Files.createDirectories(folder)
            val shardSuffix = shardIndex?.let { "-shard-${it + 1}" }.orEmpty()
            val base = flowFolderName(flowName.replace("/", "_"), shardSuffix)
            var candidate = folder.resolve(base)
            var n = 2
            while (Files.exists(candidate)) {
                candidate = folder.resolve("$base-$n")
                n++
            }
            return Files.createDirectories(candidate)
        }

        /**
         * Most file systems take no more than 255 bytes for one name of a path. A longer name is cut where a
         * character ends, and gets a short hash of the whole name, so that two long names that start alike
         * still get folders of their own.
         */
        fun flowFolderName(flowName: String, shardSuffix: String): String {
            val bytes = flowName.toByteArray(Charsets.UTF_8)
            if (bytes.size <= FLOW_NAME_MAX_BYTES) return "$flowName$shardSuffix"

            // Back off the bytes that continue a character (10xxxxxx), so that none is cut in two.
            var cut = FLOW_NAME_MAX_BYTES
            while ((bytes[cut].toInt() and 0xC0) == 0x80) cut--

            val hash = MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
                .take(FLOW_NAME_HASH_LENGTH)
            return String(bytes, 0, cut, Charsets.UTF_8) + "-$hash$shardSuffix"
        }

        /**
         * Deletes the folders beside [folder] that were last changed more than [days] days ago: the runs of
         * before. What cannot be deleted is left.
         */
        fun deleteOldRuns(folder: Path, days: Long = 14, now: Instant = Instant.now()) {
            try {
                val limit = now.minus(Duration.of(days, ChronoUnit.DAYS))
                val old = Files.walk(folder.toAbsolutePath().parent).use { walk ->
                    walk.filter { path ->
                        val changed = Files.getAttribute(path, "basic:lastModifiedTime") as FileTime
                        Files.isDirectory(path) && changed.toInstant().isBefore(limit)
                    }.sorted(Comparator.reverseOrder()).toList()
                }
                old.forEach { dir ->
                    Files.walk(dir).use { walk -> walk.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
                }
            } catch (e: Exception) {
                // Old runs are in nobody's way. The run that just ended is not failed over them.
            }
        }
    }
}
