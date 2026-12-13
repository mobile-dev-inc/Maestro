package maestro.cli.engine

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Starts [FakeEngineApi] as engine processes, for a test that talks to an engine's API. The requests they are
 * sent are written down in [dir], in the order they arrive.
 */
internal class FakeEngines(
    private val dir: Path,
    /** The devices that are up, where a test wants others than the fake engine's one phone. */
    private val up: String? = null,
) : AutoCloseable {

    private val requestsFile = dir.resolve("requests.txt")
    val processes = CopyOnWriteArrayList<Process>()
    private val apis = CopyOnWriteArrayList<EngineApi>()

    /** An engine's API, with an engine process of its own, started when it is first asked something. */
    fun api(): EngineApi = EngineApi(::start).also { apis += it }

    /** Every request made so far, as it was sent. */
    fun requests(): List<String> = if (Files.exists(requestsFile)) Files.readAllLines(requestsFile) else emptyList()

    /** The requests for [method], as they were sent. */
    fun requests(method: String): List<String> = requests().filter { "\"method\":\"$method\"" in it }

    private fun start(): Process {
        val java = Paths.get(System.getProperty("java.home"), "bin", "java").toString()
        val builder = ProcessBuilder(java, "-classpath", System.getProperty("java.class.path"), FakeEngineApi::class.java.name)
            .redirectError(ProcessBuilder.Redirect.INHERIT)
        builder.environment().apply {
            put("FAKE_ENGINE_REQUESTS", requestsFile.toString())
            up?.let { put("FAKE_ENGINE_UP", it) }
        }
        return builder.start().also { processes += it }
    }

    override fun close() {
        apis.forEach { it.close() }
        processes.forEach { it.destroyForcibly().waitFor() }
    }
}
