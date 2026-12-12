package maestro.cli.engine

import java.nio.file.Path
import java.nio.file.Paths

/**
 * Runs an engine as a child JVM that takes this process's place at the terminal: it reads and writes the same
 * stdin, stdout and stderr, in the same directory and environment, and its exit code is handed back.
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

    fun run(arguments: List<String>): Int {
        val process = ProcessBuilder(command(arguments)).inheritIO().start()
        Runtime.getRuntime().addShutdownHook(Thread({ stop(process) }, "stop-engine"))
        return process.waitFor()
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
        if (!process.isAlive) return
        // On Windows destroy() does not ask, it kills, and the engine would lose its own shutdown. What stops a
        // console process there is a console event, and the engine has had the same one.
        if (!windows) process.destroy()
        process.waitFor()
    }
}
