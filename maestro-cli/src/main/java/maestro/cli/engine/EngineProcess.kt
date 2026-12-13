package maestro.cli.engine

import java.nio.file.Path
import java.nio.file.Paths

/**
 * Starts an engine as a child JVM, in the same directory and environment as this process.
 *
 * [run] gives it this process's place at the terminal: it reads and writes the same stdin, stdout and stderr,
 * and its exit code is handed back. [startApi] keeps its stdin and stdout for talking to it. See [EngineApi].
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
     * Runs the engine and returns its exit code. It does not return once this process has been told to stop:
     * then the run was cut short, and this process ends with the engine, with nothing more to do or to say.
     */
    fun run(arguments: List<String>): Int {
        val process = ProcessBuilder(command(arguments)).inheritIO().start()
        Runtime.getRuntime().addShutdownHook(Thread({ stop(process) }, "stop-engine"))
        if (!windows) dieOfInterrupt(after = { stop(process) })
        val exitCode = process.waitFor()
        while (stopping) Thread.sleep(Long.MAX_VALUE)
        return exitCode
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

    @Volatile
    private var stopping = false

    companion object {
        /** What an engine is started with, in the place of a command, to serve its API. */
        const val API_MODE = "api"
    }

    /**
     * Runs when this process is told to stop while the engine is still going.
     *
     * A Ctrl-C needs no passing on: the terminal sends it to both processes. A signal sent to this process
     * alone does, or the engine would run on with nothing in front of it. Either way this process stays until
     * the engine has finished shutting down, so that whoever started `maestro` does not get control back while
     * the engine is still closing its session and writing its last output.
     */
    private fun stop(process: Process) {
        stopping = true
        if (!process.isAlive) return
        // On Windows destroy() does not ask, it kills, and the engine would lose its own shutdown. What stops a
        // console process there is a console event, and the engine has had the same one.
        if (!windows) process.destroy()
        process.waitFor()
    }
}
