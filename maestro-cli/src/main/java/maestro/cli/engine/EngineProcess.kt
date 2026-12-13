package maestro.cli.engine

import java.nio.file.Path
import java.nio.file.Paths

/**
 * Starts an engine as a child JVM, in the same directory and environment as this process, to serve its API:
 * its stdin and stdout are kept for talking to it. See [EngineApi].
 */
internal class EngineProcess(
    private val engine: Engine,
    private val environment: Map<String, String> = System.getenv(),
    private val windows: Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true),
    /** The engine runs on the JVM the start script chose for the client, and checked the version of. */
    private val javaHome: Path = Paths.get(System.getProperty("java.home")),
) {

    fun command(arguments: List<String>): List<String> {
        val java = javaHome.resolve("bin").resolve(if (windows) "java.exe" else "java").toString()
        val rest = engine.jvmArgs +
            JvmOptions.fromEnvironment(environment, windows) +
            listOf("-classpath", engine.classpath, engine.mainClass) +
            arguments
        return listOf(java) + if (windows) rest.map(WindowsArguments::quote) else rest
    }

    /**
     * Starts the engine for its API, which it serves when `api` is its first argument. What the engine prints
     * for a person to read still goes to this process's stderr.
     *
     * [logs] is a folder for the engine to keep its log in, and [verbose] has it print the log as well.
     */
    fun startApi(logs: Path? = null, verbose: Boolean = false): Process =
        ProcessBuilder(apiCommand(logs, verbose))
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start()

    fun apiCommand(logs: Path? = null, verbose: Boolean = false): List<String> {
        val arguments = listOfNotNull("--logs".takeIf { logs != null }, logs?.toAbsolutePath()?.toString(), "--verbose".takeIf { verbose })
        return command(listOf(API_MODE) + arguments)
    }

    companion object {
        /** What an engine is started with, in the place of a command, to serve its API. */
        const val API_MODE = "api"
    }
}
